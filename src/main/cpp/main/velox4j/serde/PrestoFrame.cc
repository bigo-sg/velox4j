/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "velox4j/serde/PrestoFrame.h"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <limits>
#include <string>
#include <vector>

#include <folly/container/F14Map.h>
#include <folly/json/json.h>

#include "velox/buffer/Buffer.h"
#include "velox/common/base/BitUtil.h"
#include "velox/common/memory/ByteStream.h"
#include "velox/common/memory/Memory.h"
#include "velox/serializers/PrestoSerializer.h"
#include "velox/type/Type.h"
#include "velox/vector/ComplexVector.h"

namespace velox4j {
namespace serde {

using namespace facebook::velox;

namespace {

serializer::presto::PrestoVectorSerde::PrestoOptions losslessOptions() {
  serializer::presto::PrestoVectorSerde::PrestoOptions options;
  // Presto's shuffle format truncates timestamps to millisecond precision by
  // default; keep the full (seconds, nanos) precision instead.
  options.useLosslessTimestamp = true;
  return options;
}

// Consecutive frames usually repeat a handful of types (e.g. one RowVector
// schema per edge, a few plan-JSON vector fields), so keep parsed types in a
// per-thread map keyed by the type JSON. thread_local makes the cache safe
// under concurrent JNI calls without locking; sharing the cached TypePtr is
// fine because Type is immutable. The entry cap bounds memory: exceeding it
// means the schema working set is too large for caching to pay off, so the
// whole map is dropped rather than tracking an eviction order.
TypePtr parseCachedType(const char* json, int32_t len) {
  using TypeCache = folly::F14FastMap<std::string, TypePtr>;
  constexpr std::size_t kMaxCachedTypes = 32;
  thread_local TypeCache cache;
  const std::string_view key(json, len);
  if (auto it = cache.find(key); it != cache.end()) {
    return it->second;
  }
  if (cache.size() >= kMaxCachedTypes) {
    cache.clear();
  }
  auto type = Type::create(folly::parseJson(std::string(key)));
  cache.emplace(std::string(key), type);
  return type;
}

// folly::dynamic's default object iterates in a hash-derived order that can
// differ between map instances, so folly::toJson on a serialized type is not
// byte-stable: the same type may emit different key orders in consecutive
// frames, and the read side keys its type cache by exactly these bytes. Emit
// a canonical form instead: object keys sorted, array order kept (it carries
// semantics, e.g. row children), leaf values via folly::toJson. Type::create
// on the read side is key-based, so it accepts the canonical form unchanged.
std::string canonicalJson(const folly::dynamic& value) {
  if (value.isObject()) {
    std::vector<std::string> keys;
    keys.reserve(value.size());
    for (const auto& item : value.items()) {
      keys.push_back(item.first.asString());
    }
    std::sort(keys.begin(), keys.end());
    std::string out = "{";
    for (std::size_t i = 0; i < keys.size(); ++i) {
      if (i > 0) {
        out += ',';
      }
      out += folly::toJson(keys[i]);
      out += ':';
      out += canonicalJson(value.at(keys[i]));
    }
    out += '}';
    return out;
  }
  if (value.isArray()) {
    std::string out = "[";
    for (std::size_t i = 0; i < value.size(); ++i) {
      if (i > 0) {
        out += ',';
      }
      out += canonicalJson(value[i]);
    }
    out += ']';
    return out;
  }
  return folly::toJson(value);
}

// Canonicalizing a wide row type walks every child, so keep the canonical
// header per type instance in a per-thread map, mirroring the read-side
// type cache. The lookup key is instance identity, not velox's structural
// operator==/equals (a recursive virtual walk that would cost as much as
// the canonicalization itself): Type is immutable, so the same instance
// always means the same type, and each entry holds the shared_ptr, keeping
// its instance alive so the address key cannot be reused by a different
// Type while cached — a miss on a structurally equal type only costs the
// walk, never correctness. The cap bounds memory; on overflow the schema
// working set is too large for caching to pay off, so the whole map is
// dropped (same policy as the read side).
std::string canonicalTypeJson(const TypePtr& type) {
  struct HeaderEntry {
    std::shared_ptr<const Type> pin;
    std::string json;
  };
  using HeaderCache = folly::F14FastMap<const Type*, HeaderEntry>;
  constexpr std::size_t kMaxCachedHeaders = 32;
  thread_local HeaderCache cache;
  if (auto it = cache.find(type.get()); it != cache.end()) {
    return it->second.json;
  }
  if (cache.size() >= kMaxCachedHeaders) {
    cache.clear();
  }
  auto json = canonicalJson(type->serialize());
  cache.emplace(type.get(), HeaderEntry{type, json});
  return json;
}

// The frame header: a magic so a reader can tell a frame from anything else
// (a corrupt input, or bytes in the former VectorSaver format that velox
// core still writes into plan JSON), then the flags byte.
constexpr char kFrameMagic[4] = {'V', '4', 'P', 'F'};
constexpr uint8_t kFrameWrapped = 1;
constexpr uint8_t kFrameTopLevelNulls = 2;
constexpr size_t kFrameMagicSize = sizeof(kFrameMagic);

// Both lengths travel as int32; a larger frame is refused on the write side
// rather than truncated into a corrupt prefix.
constexpr size_t kMaxFrameLength = std::numeric_limits<int32_t>::max();

// The presto columnar format has no encoding for UNKNOWN-typed columns
// (velox's own shuffle serializer has neither): left to the generic flat
// path it reads uninitialized UnknownValue storage. Refused up front with a
// message, instead of undefined behavior deep in the serializer.
void checkNoUnknownColumns(const TypePtr& type, const TypePtr& root) {
  if (type->kind() == TypeKind::UNKNOWN) {
    VELOX_UNSUPPORTED(
        "UNKNOWN-typed columns cannot travel the presto vector frame: {} in {}",
        type->toString(),
        root->toString());
  }
  for (size_t i = 0; i < type->size(); ++i) {
    checkNoUnknownColumns(type->childAt(i), root);
  }
}

// Both ends of the JNI boundary are little-endian in practice, and the presto
// page itself is little-endian by format; the lengths follow suit.
void appendInt32(std::string& out, int32_t value) {
  out.append(reinterpret_cast<const char*>(&value), sizeof(value));
}

// An OutputStream over a std::string with a write cursor. The batch
// serializer writes the page, then seeks back to patch its CRC and returns
// to the end (flushStreams), so write() overwrites in place behind the
// cursor and appends at it; tellp()/seekp() are positions in the string.
// This lets the page land in the frame buffer itself, behind a reserved
// length prefix patched afterwards, instead of an ostringstream that is
// then copied into the frame.
class StringOutputStream : public OutputStream {
 public:
  explicit StringOutputStream(std::string& out)
      : out_(out), position_(out.size()) {}

  void write(const char* s, std::streamsize count) override {
    const auto end = position_ + static_cast<size_t>(count);
    if (end > out_.size()) {
      out_.resize(end);
    }
    std::memcpy(out_.data() + position_, s, count);
    position_ = end;
  }

  std::streampos tellp() const override {
    return position_;
  }

  void seekp(std::streampos pos) override {
    position_ = pos;
  }

 private:
  std::string& out_;
  size_t position_;
};

} // namespace

void writePrestoFrame(const VectorPtr& vector, std::string& out) {
  static const auto kSerde =
      std::make_shared<serializer::presto::PrestoVectorSerde>();
  const auto options = losslessOptions();

  // Lazy vectors load first. A row encoding goes as is; anything else -
  // non-row types, and row types wrapped in a constant or a dictionary -
  // rides in a single-column wrapper row, which the batch serializer
  // handles with the encoding preserved. The flag tells the read side to
  // unwrap: the type alone could not tell a wrapped row from a plain one.
  const auto& loaded = BaseVector::loadedVectorShared(vector);
  RowVectorPtr row;
  uint8_t flags = 0;
  if (loaded->encoding() == VectorEncoding::Simple::ROW) {
    row = std::static_pointer_cast<RowVector>(loaded);
  } else {
    flags |= kFrameWrapped;
    row = std::make_shared<RowVector>(
        loaded->pool(),
        ROW({"c0"}, {loaded->type()}),
        nullptr,
        loaded->size(),
        std::vector<VectorPtr>{loaded});
  }

  checkNoUnknownColumns(row->type(), row->type());

  // A presto page carries the columns only: the row's own null mask travels
  // after the payload so top-level null rows survive the round trip. The
  // wrapper row never has nulls of its own.
  BufferPtr nulls;
  if (!(flags & kFrameWrapped) && row->nulls()) {
    flags |= kFrameTopLevelNulls;
    nulls = row->nulls();
  }

  // Canonical (sorted-key) JSON: byte-stable across calls, so frames of the
  // same schema carry identical headers and hit the read-side type cache.
  const std::string typeJson = canonicalTypeJson(row->type());
  VELOX_CHECK_LE(
      typeJson.size(),
      kMaxFrameLength,
      "Frame type JSON exceeds the int32 length prefix");
  out.append(kFrameMagic, kFrameMagicSize);
  out.push_back(static_cast<char>(flags));
  appendInt32(out, static_cast<int32_t>(typeJson.size()));
  out.append(typeJson);

  // The batch serializer preserves input encodings (dictionary, RLE) and
  // serializes each child over one bulk row range (serializeSingleColumn
  // instead builds flat streams and decomposes row vectors into single-row
  // ranges). The page is written straight into 'out' behind a reserved
  // length prefix patched once the size is known, so the payload's only
  // pass through memory before the JNI copy is the serializer's own flush.
  // Its scratch comes from the vector's pool, so it is accounted to the
  // session like the vector itself.
  const auto payloadLengthPos = out.size();
  appendInt32(out, 0);
  auto serializer = kSerde->createBatchSerializer(row->pool(), &options);
  StringOutputStream stream(out);
  Scratch scratch;
  IndexRange ranges[1] = {IndexRange{0, row->size()}};
  serializer->serialize(
      row, folly::Range<const IndexRange*>(ranges, 1), scratch, &stream);
  const size_t payloadLength = out.size() - payloadLengthPos - sizeof(int32_t);
  VELOX_CHECK_LE(
      payloadLength,
      kMaxFrameLength,
      "Frame payload exceeds the int32 length prefix");
  const int32_t payloadLength32 = static_cast<int32_t>(payloadLength);
  std::memcpy(out.data() + payloadLengthPos, &payloadLength32, sizeof(int32_t));

  if (nulls) {
    const size_t maskBytes = bits::nbytes(row->size());
    VELOX_CHECK_GE(
        nulls->size(),
        maskBytes,
        "Row null mask is shorter than its row count");
    out.append(reinterpret_cast<const char*>(nulls->as<uint64_t>()), maskBytes);
  }
}

VectorPtr readPrestoFrame(
    const char*& pos,
    const char* const end,
    memory::MemoryPool* pool) {
  static const auto kSerde =
      std::make_shared<serializer::presto::PrestoVectorSerde>();
  const auto options = losslessOptions();

  // Every length is checked against the bytes actually left: a negative one
  // would pass a naive "pos + len <= end" and walk the pointer backwards.
  const auto readInt32 = [&](int32_t& value) {
    VELOX_CHECK_GE(
        end - pos,
        static_cast<std::ptrdiff_t>(sizeof(int32_t)),
        "Truncated framed vector payload");
    std::memcpy(&value, pos, sizeof(int32_t));
    pos += sizeof(int32_t);
  };
  const auto readBytes = [&](size_t length) {
    VELOX_CHECK(pos + length <= end, "Truncated framed vector payload");
    const char* start = pos;
    pos += length;
    return start;
  };

  VELOX_CHECK_GE(
      end - pos,
      static_cast<std::ptrdiff_t>(kFrameMagicSize + 1),
      "Truncated framed vector payload");
  VELOX_CHECK(
      std::memcmp(pos, kFrameMagic, kFrameMagicSize) == 0,
      "Not a presto vector frame (bad magic)");
  pos += kFrameMagicSize;
  const uint8_t flags = static_cast<uint8_t>(*pos++);
  VELOX_CHECK(
      !((flags & kFrameWrapped) && (flags & kFrameTopLevelNulls)),
      "Corrupt framed vector payload: a wrapped frame carries no top-level nulls");

  int32_t typeJsonLen = 0;
  readInt32(typeJsonLen);
  VELOX_CHECK(
      typeJsonLen >= 0 && typeJsonLen <= end - pos,
      "Corrupt framed vector payload: bad type JSON length {}",
      typeJsonLen);
  const auto type = parseCachedType(pos, typeJsonLen);
  pos += typeJsonLen;

  int32_t payloadLen = 0;
  readInt32(payloadLen);
  VELOX_CHECK(
      payloadLen >= 0 && payloadLen <= end - pos,
      "Corrupt framed vector payload: bad payload length {}",
      payloadLen);
  ByteRange byteRange{
      reinterpret_cast<uint8_t*>(const_cast<char*>(pos)),
      static_cast<int64_t>(payloadLen),
      0};
  BufferInputStream stream(std::vector<ByteRange>{byteRange});
  pos += payloadLen;

  // Unwrap by the flag, not by the type: the frame type is the wrapper's
  // ROW("c0", T), whose child T may itself be a row type (a constant or
  // dictionary over a row), which the type alone could not tell from a
  // plain row vector.
  VELOX_CHECK(
      type->isRow(), "Frame type {} is not a row type", type->toString());
  RowVectorPtr row;
  kSerde->deserialize(&stream, pool, asRowType(type), &row, &options);
  if (flags & kFrameWrapped) {
    VELOX_CHECK_NOT_NULL(row, "Missing wrapper row in frame");
    return row->childAt(0);
  }
  if (!(flags & kFrameTopLevelNulls)) {
    return row;
  }
  // The page carried the columns; the row's own null mask follows it.
  const auto maskWords = bits::nwords(row->size());
  const auto maskBytes = bits::nbytes(row->size());
  const auto* mask = readBytes(maskBytes);
  // The words beyond the mask are zeroed, so the padding bits past the row
  // count read as non-null.
  auto nulls = AlignedBuffer::allocate<uint64_t>(maskWords, pool, uint64_t(0));
  std::memcpy(nulls->asMutable<uint64_t>(), mask, maskBytes);
  return std::make_shared<RowVector>(
      row->pool(), row->type(), std::move(nulls), row->size(), row->children());
}

std::vector<VectorPtr> decodePrestoFrames(
    const std::string& binary,
    memory::MemoryPool* pool) {
  std::vector<VectorPtr> vectors;
  const char* pos = binary.data();
  const char* const end = binary.data() + binary.size();
  while (pos < end) {
    vectors.push_back(readPrestoFrame(pos, end, pool));
  }
  return vectors;
}

} // namespace serde
} // namespace velox4j
