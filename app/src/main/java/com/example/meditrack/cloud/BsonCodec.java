package com.example.meditrack.cloud;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java BSON specification (bsonspec.org) encoder and decoder for MongoDB wire protocol.
 */
public final class BsonCodec {

    private static final byte TYPE_DOUBLE = 0x01;
    private static final byte TYPE_STRING = 0x02;
    private static final byte TYPE_DOCUMENT = 0x03;
    private static final byte TYPE_ARRAY = 0x04;
    private static final byte TYPE_BINARY = 0x05;
    private static final byte TYPE_UNDEFINED = 0x06;
    private static final byte TYPE_OBJECT_ID = 0x07;
    private static final byte TYPE_BOOLEAN = 0x08;
    private static final byte TYPE_DATETIME = 0x09;
    private static final byte TYPE_NULL = 0x0A;
    private static final byte TYPE_REGEX = 0x0B;
    private static final byte TYPE_DB_POINTER = 0x0C;
    private static final byte TYPE_JS_CODE = 0x0D;
    private static final byte TYPE_SYMBOL = 0x0E;
    private static final byte TYPE_JS_CODE_WS = 0x0F;
    private static final byte TYPE_INT32 = 0x10;
    private static final byte TYPE_TIMESTAMP = 0x11;
    private static final byte TYPE_INT64 = 0x12;
    private static final byte TYPE_DECIMAL128 = 0x13;
    private static final byte TYPE_MIN_KEY = (byte) 0xFF;
    private static final byte TYPE_MAX_KEY = 0x7F;

    private BsonCodec() {
    }

    public static byte[] encode(BsonDoc doc) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Map.Entry<String, Object> entry : doc.asMap().entrySet()) {
            encodeElement(body, entry.getKey(), entry.getValue());
        }
        body.write(0x00); // EOO
        byte[] bodyBytes = body.toByteArray();

        ByteArrayOutputStream full = new ByteArrayOutputStream(4 + bodyBytes.length);
        writeInt32LE(full, 4 + bodyBytes.length);
        full.write(bodyBytes);
        return full.toByteArray();
    }

    private static void encodeElement(ByteArrayOutputStream out, String name, Object value) throws IOException {
        if (value == null) {
            out.write(TYPE_NULL);
            writeCString(out, name);
        } else if (value instanceof String) {
            out.write(TYPE_STRING);
            writeCString(out, name);
            byte[] utf8 = ((String) value).getBytes(StandardCharsets.UTF_8);
            writeInt32LE(out, utf8.length + 1);
            out.write(utf8);
            out.write(0x00);
        } else if (value instanceof Integer) {
            out.write(TYPE_INT32);
            writeCString(out, name);
            writeInt32LE(out, (Integer) value);
        } else if (value instanceof Long) {
            out.write(TYPE_INT64);
            writeCString(out, name);
            writeInt64LE(out, (Long) value);
        } else if (value instanceof Double || value instanceof Float) {
            out.write(TYPE_DOUBLE);
            writeCString(out, name);
            writeInt64LE(out, Double.doubleToRawLongBits(((Number) value).doubleValue()));
        } else if (value instanceof Boolean) {
            out.write(TYPE_BOOLEAN);
            writeCString(out, name);
            out.write(((Boolean) value) ? 1 : 0);
        } else if (value instanceof Date) {
            out.write(TYPE_DATETIME);
            writeCString(out, name);
            writeInt64LE(out, ((Date) value).getTime());
        } else if (value instanceof BsonDoc) {
            out.write(TYPE_DOCUMENT);
            writeCString(out, name);
            out.write(encode((BsonDoc) value));
        } else if (value instanceof List) {
            out.write(TYPE_ARRAY);
            writeCString(out, name);
            List<?> list = (List<?>) value;
            BsonDoc arrDoc = new BsonDoc();
            for (int i = 0; i < list.size(); i++) {
                arrDoc.put(String.valueOf(i), list.get(i));
            }
            out.write(encode(arrDoc));
        } else if (value instanceof BsonDoc.BsonBinary) {
            BsonDoc.BsonBinary bin = (BsonDoc.BsonBinary) value;
            out.write(TYPE_BINARY);
            writeCString(out, name);
            writeInt32LE(out, bin.data.length);
            out.write(bin.subtype);
            out.write(bin.data);
        } else if (value instanceof byte[]) {
            byte[] raw = (byte[]) value;
            out.write(TYPE_BINARY);
            writeCString(out, name);
            writeInt32LE(out, raw.length);
            out.write(0x00);
            out.write(raw);
        } else if (value instanceof BsonDoc.BsonObjectId) {
            out.write(TYPE_OBJECT_ID);
            writeCString(out, name);
            out.write(((BsonDoc.BsonObjectId) value).bytes);
        } else if (value instanceof BsonDoc.BsonTimestamp) {
            out.write(TYPE_TIMESTAMP);
            writeCString(out, name);
            writeInt64LE(out, ((BsonDoc.BsonTimestamp) value).raw);
        } else {
            throw new IOException("Unsupported BSON value type for key '" + name + "': " + value.getClass().getName());
        }
    }

    public static BsonDoc decode(byte[] bytes) throws IOException {
        int[] offset = new int[]{0};
        return decodeDocument(bytes, offset);
    }

    public static BsonDoc decodeDocument(byte[] data, int[] pos) throws IOException {
        int start = pos[0];
        if (start + 5 > data.length) {
            throw new IOException("Truncated BSON document");
        }
        int totalLen = readInt32LE(data, pos[0]);
        pos[0] += 4;
        int end = start + totalLen;
        if (totalLen < 5 || end > data.length) {
            throw new IOException("Invalid BSON document length: " + totalLen);
        }

        BsonDoc doc = new BsonDoc();
        while (pos[0] < end - 1) {
            byte type = data[pos[0]++];
            if (type == 0x00) {
                break;
            }
            String key = readCString(data, pos, end);
            Object val = decodeValue(type, data, pos, end);
            doc.put(key, val);
        }
        // Advance past trailing 0x00 if not already at end
        pos[0] = end;
        return doc;
    }

    private static Object decodeValue(byte type, byte[] data, int[] pos, int end) throws IOException {
        switch (type) {
            case TYPE_DOUBLE: {
                long bits = readInt64LE(data, pos[0]);
                pos[0] += 8;
                return Double.longBitsToDouble(bits);
            }
            case TYPE_STRING:
            case TYPE_JS_CODE:
            case TYPE_SYMBOL: {
                int strLen = readInt32LE(data, pos[0]);
                pos[0] += 4;
                if (strLen < 1 || pos[0] + strLen > end) {
                    throw new IOException("Invalid BSON string length: " + strLen);
                }
                String s = new String(data, pos[0], strLen - 1, StandardCharsets.UTF_8);
                pos[0] += strLen;
                return s;
            }
            case TYPE_DOCUMENT: {
                return decodeDocument(data, pos);
            }
            case TYPE_ARRAY: {
                BsonDoc arrDoc = decodeDocument(data, pos);
                return new ArrayList<>(arrDoc.asMap().values());
            }
            case TYPE_BINARY: {
                int len = readInt32LE(data, pos[0]);
                pos[0] += 4;
                byte subtype = data[pos[0]++];
                if (len < 0 || pos[0] + len > end) {
                    throw new IOException("Invalid BSON binary length: " + len);
                }
                byte[] bytes = new byte[len];
                System.arraycopy(data, pos[0], bytes, 0, len);
                pos[0] += len;
                return new BsonDoc.BsonBinary(subtype, bytes);
            }
            case TYPE_UNDEFINED:
            case TYPE_NULL:
            case TYPE_MIN_KEY:
            case TYPE_MAX_KEY: {
                return null;
            }
            case TYPE_OBJECT_ID: {
                byte[] oid = new byte[12];
                System.arraycopy(data, pos[0], oid, 0, 12);
                pos[0] += 12;
                return new BsonDoc.BsonObjectId(oid);
            }
            case TYPE_BOOLEAN: {
                return data[pos[0]++] != 0;
            }
            case TYPE_DATETIME: {
                long millis = readInt64LE(data, pos[0]);
                pos[0] += 8;
                return new Date(millis);
            }
            case TYPE_REGEX: {
                String pattern = readCString(data, pos, end);
                String options = readCString(data, pos, end);
                return "/" + pattern + "/" + options;
            }
            case TYPE_DB_POINTER: {
                int strLen = readInt32LE(data, pos[0]);
                pos[0] += 4 + strLen + 12;
                return null;
            }
            case TYPE_JS_CODE_WS: {
                int blockLen = readInt32LE(data, pos[0]);
                pos[0] += blockLen;
                return null;
            }
            case TYPE_INT32: {
                int v = readInt32LE(data, pos[0]);
                pos[0] += 4;
                return v;
            }
            case TYPE_TIMESTAMP: {
                long raw = readInt64LE(data, pos[0]);
                pos[0] += 8;
                return new BsonDoc.BsonTimestamp(raw);
            }
            case TYPE_INT64: {
                long v = readInt64LE(data, pos[0]);
                pos[0] += 8;
                return v;
            }
            case TYPE_DECIMAL128: {
                byte[] raw = new byte[16];
                System.arraycopy(data, pos[0], raw, 0, 16);
                pos[0] += 16;
                return raw;
            }
            default:
                throw new IOException("Unsupported BSON element type: 0x" + Integer.toHexString(type & 0xFF));
        }
    }

    private static void writeCString(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
        out.write(0x00);
    }

    private static String readCString(byte[] data, int[] pos, int end) throws IOException {
        int start = pos[0];
        int i = start;
        while (i < end && data[i] != 0x00) {
            i++;
        }
        if (i >= end) {
            throw new IOException("Unterminated BSON cstring");
        }
        String s = new String(data, start, i - start, StandardCharsets.UTF_8);
        pos[0] = i + 1;
        return s;
    }

    public static void writeInt32LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    public static void writeInt64LE(ByteArrayOutputStream out, long v) {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((v >>> (i * 8)) & 0xFF));
        }
    }

    public static int readInt32LE(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    public static long readInt64LE(byte[] data, int offset) {
        long res = 0;
        for (int i = 0; i < 8; i++) {
            res |= ((long) (data[offset + i] & 0xFF)) << (i * 8);
        }
        return res;
    }
}
