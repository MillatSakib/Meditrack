package com.example.meditrack.cloud;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight ordered BSON document representation.
 */
public class BsonDoc {

    private final LinkedHashMap<String, Object> fields = new LinkedHashMap<>();

    public BsonDoc() {
    }

    public BsonDoc(String key, Object value) {
        fields.put(key, value);
    }

    public BsonDoc put(String key, Object value) {
        fields.put(key, value);
        return this;
    }

    public Object get(String key) {
        return fields.get(key);
    }

    public boolean containsKey(String key) {
        return fields.containsKey(key);
    }

    public Map<String, Object> asMap() {
        return fields;
    }

    public String getString(String key) {
        Object val = fields.get(key);
        return val != null ? String.valueOf(val) : null;
    }

    public String getString(String key, String defaultVal) {
        String val = getString(key);
        return val != null ? val : defaultVal;
    }

    public int getInt(String key, int defaultVal) {
        Object val = fields.get(key);
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        return defaultVal;
    }

    public long getLong(String key, long defaultVal) {
        Object val = fields.get(key);
        if (val instanceof Number) {
            return ((Number) val).longValue();
        }
        return defaultVal;
    }

    public double getDouble(String key, double defaultVal) {
        Object val = fields.get(key);
        if (val instanceof Number) {
            return ((Number) val).doubleValue();
        }
        return defaultVal;
    }

    public boolean getBoolean(String key, boolean defaultVal) {
        Object val = fields.get(key);
        if (val instanceof Boolean) {
            return (Boolean) val;
        }
        return defaultVal;
    }

    public BsonDoc getDoc(String key) {
        Object val = fields.get(key);
        return val instanceof BsonDoc ? (BsonDoc) val : null;
    }

    @SuppressWarnings("unchecked")
    public List<Object> getList(String key) {
        Object val = fields.get(key);
        return val instanceof List ? (List<Object>) val : null;
    }

    public BsonBinary getBinary(String key) {
        Object val = fields.get(key);
        return val instanceof BsonBinary ? (BsonBinary) val : null;
    }

    @Override
    public String toString() {
        return fields.toString();
    }

    public static final class BsonBinary {
        public final byte subtype;
        public final byte[] data;

        public BsonBinary(byte subtype, byte[] data) {
            this.subtype = subtype;
            this.data = data != null ? data : new byte[0];
        }
    }

    public static final class BsonObjectId {
        public final byte[] bytes;

        public BsonObjectId(byte[] bytes) {
            this.bytes = bytes;
        }

        public String toHex() {
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        }

        @Override
        public String toString() {
            return toHex();
        }
    }

    public static final class BsonTimestamp {
        public final long raw;

        public BsonTimestamp(long raw) {
            this.raw = raw;
        }
    }
}
