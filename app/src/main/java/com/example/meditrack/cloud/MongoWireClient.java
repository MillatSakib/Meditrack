package com.example.meditrack.cloud;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure-Java Android-compatible MongoDB Wire Protocol (OP_MSG + TLS + SCRAM-SHA-256) client.
 *
 * Uses only standard Java/Android API 21+ primitives (SSLSocket, Mac/HmacSHA256, MessageDigest,
 * HttpURLConnection for SRV/TXT DoH resolution) and avoids javax.naming / javax.security.sasl
 * classes that are missing from Android ART and crash the standard server-side MongoDB Java driver.
 */
public class MongoWireClient {

    private static final int OP_MSG = 2013;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final int DOH_TIMEOUT_MS = 6_000;

    private final String username;
    private final String password;
    private final String srvHost;
    private final boolean isSrv;
    private final String databaseName;
    private String authSource;

    private final List<String> seedHosts = new ArrayList<>();
    private final AtomicInteger requestIdCounter = new AtomicInteger(1);
    private final SecureRandom secureRandom = new SecureRandom();

    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private String connectedHostPort;
    private boolean indexesEnsured = false;

    public static class MongoCommandException extends IOException {
        public final int code;
        public final String codeName;

        public MongoCommandException(int code, String codeName, String message) {
            super(message);
            this.code = code;
            this.codeName = codeName;
        }
    }

    public MongoWireClient(String uri, String databaseName) {
        this.databaseName = databaseName;
        this.authSource = MongoConfig.DEFAULT_AUTH_SOURCE;

        String trimmed = uri != null ? uri.trim() : "";
        if (trimmed.isEmpty()) {
            this.isSrv = false;
            this.srvHost = "";
            this.username = "";
            this.password = "";
            return;
        }
        String rest;
        if (trimmed.startsWith("mongodb+srv://")) {
            this.isSrv = true;
            rest = trimmed.substring("mongodb+srv://".length());
        } else if (trimmed.startsWith("mongodb://")) {
            this.isSrv = false;
            rest = trimmed.substring("mongodb://".length());
        } else {
            throw new IllegalArgumentException("Unsupported MongoDB URI scheme");
        }

        // Split query options
        String query = null;
        int qIdx = rest.indexOf('?');
        if (qIdx >= 0) {
            query = rest.substring(qIdx + 1);
            rest = rest.substring(0, qIdx);
        }

        // Strip optional path (/dbname)
        int slashIdx = rest.indexOf('/');
        if (slashIdx >= 0) {
            rest = rest.substring(0, slashIdx);
        }

        // Extract credentials user:pass@host
        int atIdx = rest.lastIndexOf('@');
        if (atIdx >= 0) {
            String creds = rest.substring(0, atIdx);
            rest = rest.substring(atIdx + 1);
            int colonIdx = creds.indexOf(':');
            if (colonIdx >= 0) {
                this.username = urlDecode(creds.substring(0, colonIdx));
                this.password = urlDecode(creds.substring(colonIdx + 1));
            } else {
                this.username = urlDecode(creds);
                this.password = "";
            }
        } else {
            this.username = "";
            this.password = "";
        }

        this.srvHost = rest;
        if (!this.isSrv) {
            for (String h : rest.split(",")) {
                String host = h.trim();
                if (!host.isEmpty()) {
                    seedHosts.add(host.contains(":") ? host : (host + ":27017"));
                }
            }
        }

        if (query != null) {
            parseQueryOptions(query);
        }
    }

    private void parseQueryOptions(String query) {
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = pair.substring(0, eq).trim();
                String v = urlDecode(pair.substring(eq + 1).trim());
                if ("authSource".equalsIgnoreCase(k) && !v.isEmpty()) {
                    this.authSource = v;
                }
            }
        }
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ==================== CONNECTION & HANDSHAKE ====================

    private synchronized void ensureConnected() throws IOException {
        if (socket != null && socket.isConnected() && !socket.isClosed()) {
            return;
        }
        closeQuietly();

        if ((srvHost == null || srvHost.isEmpty()) && seedHosts.isEmpty()) {
            throw new IOException("MongoDB URI is not configured in .env");
        }
        List<String> candidates = resolveCandidateHosts();
        if (candidates.isEmpty()) {
            throw new IOException("Unable to resolve MongoDB Atlas hosts for " + srvHost);
        }

        IOException lastError = null;
        String discoveredPrimary = null;

        // First pass: connect to a candidate host, run hello to locate writable primary
        for (String hostPort : candidates) {
            try {
                openTlsSocket(hostPort);
                BsonDoc helloResp = runHello();
                if (isPrimary(helloResp)) {
                    authenticateScram(helloResp);
                    connectedHostPort = hostPort;
                    return;
                }
                String primary = helloResp.getString("primary");
                if (primary != null && !primary.isEmpty()) {
                    discoveredPrimary = primary;
                    closeQuietly();
                    break;
                }
                closeQuietly();
            } catch (IOException e) {
                lastError = e;
                closeQuietly();
            }
        }

        // Second pass: connect directly to discovered writable primary
        if (discoveredPrimary != null) {
            try {
                openTlsSocket(discoveredPrimary);
                BsonDoc helloResp = runHello();
                if (!isPrimary(helloResp)) {
                    throw new IOException("Discovered primary " + discoveredPrimary + " is no longer writable");
                }
                authenticateScram(helloResp);
                connectedHostPort = discoveredPrimary;
                return;
            } catch (IOException e) {
                lastError = e;
                closeQuietly();
            }
        }

        throw new IOException(
                "Could not connect to MongoDB Atlas primary"
                        + (lastError != null ? (": " + lastError.getMessage()) : ""),
                lastError
        );
    }

    private boolean isPrimary(BsonDoc helloResp) {
        return helloResp.getBoolean("isWritablePrimary", false)
                || helloResp.getBoolean("ismaster", false);
    }

    private List<String> resolveCandidateHosts() {
        Set<String> hosts = new LinkedHashSet<>();
        if (connectedHostPort != null) {
            hosts.add(connectedHostPort);
        }
        if (isSrv) {
            if (seedHosts.isEmpty()) {
                List<String> srvHosts = resolveSrvViaDoh(srvHost);
                if (!srvHosts.isEmpty()) {
                    seedHosts.addAll(srvHosts);
                }
                String txtOptions = resolveTxtViaDoh(srvHost);
                if (txtOptions != null && !txtOptions.isEmpty()) {
                    parseQueryOptions(txtOptions);
                }
            }
            hosts.addAll(seedHosts);
            if (!MongoConfig.FALLBACK_SEED_HOSTS.isEmpty()) {
                hosts.addAll(MongoConfig.FALLBACK_SEED_HOSTS);
            }
        } else {
            hosts.addAll(seedHosts);
        }
        return new ArrayList<>(hosts);
    }

    private List<String> resolveSrvViaDoh(String host) {
        String srvName = "_mongodb._tcp." + host;
        String[] endpoints = new String[]{
                "https://dns.google/resolve?name=" + srvName + "&type=SRV",
                "https://cloudflare-dns.com/dns-query?name=" + srvName + "&type=SRV"
        };
        Pattern srvPattern = Pattern.compile("\"data\"\\s*:\\s*\"\\d+\\s+\\d+\\s+(\\d+)\\s+([^\"]+)\"");
        for (String endpoint : endpoints) {
            String json = httpGetJson(endpoint);
            if (json == null) continue;
            List<String> found = new ArrayList<>();
            Matcher m = srvPattern.matcher(json);
            while (m.find()) {
                String port = m.group(1);
                String target = m.group(2).trim();
                if (target.endsWith(".")) {
                    target = target.substring(0, target.length() - 1);
                }
                if (!target.isEmpty()) {
                    found.add(target + ":" + port);
                }
            }
            if (!found.isEmpty()) {
                return found;
            }
        }
        return Collections.emptyList();
    }

    private String resolveTxtViaDoh(String host) {
        String[] endpoints = new String[]{
                "https://dns.google/resolve?name=" + host + "&type=TXT",
                "https://cloudflare-dns.com/dns-query?name=" + host + "&type=TXT"
        };
        Pattern txtPattern = Pattern.compile("\"data\"\\s*:\\s*\"([^\"]+)\"");
        for (String endpoint : endpoints) {
            String json = httpGetJson(endpoint);
            if (json == null) continue;
            Matcher m = txtPattern.matcher(json);
            while (m.find()) {
                String raw = m.group(1)
                        .replace("\\u0026", "&")
                        .replace("\\\"", "")
                        .replace("\"", "")
                        .trim();
                if (raw.contains("authSource=") || raw.contains("replicaSet=")) {
                    return raw;
                }
            }
        }
        return null;
    }

    private String httpGetJson(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/dns-json");
            conn.setConnectTimeout(DOH_TIMEOUT_MS);
            conn.setReadTimeout(DOH_TIMEOUT_MS);
            if (conn.getResponseCode() != 200) {
                return null;
            }
            InputStream stream = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int r;
            while ((r = stream.read(buf)) != -1) {
                baos.write(buf, 0, r);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void openTlsSocket(String hostPort) throws IOException {
        String host = hostPort;
        int port = 27017;
        int idx = hostPort.lastIndexOf(':');
        if (idx > 0) {
            host = hostPort.substring(0, idx);
            port = Integer.parseInt(hostPort.substring(idx + 1));
        }

        Socket rawSocket = new Socket();
        rawSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        rawSocket.setSoTimeout(READ_TIMEOUT_MS);
        rawSocket.setTcpNoDelay(true);

        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket sslSocket = (SSLSocket) factory.createSocket(rawSocket, host, port, true);
        sslSocket.setSoTimeout(READ_TIMEOUT_MS);

        // Configure explicit SNI when running on Android API 24+ or Desktop JVM 8+
        try {
            SSLParameters params = sslSocket.getSSLParameters();
            Class<?> sniClass = Class.forName("javax.net.ssl.SNIHostName");
            Object sniHostName = sniClass.getConstructor(String.class).newInstance(host);
            SSLParameters.class
                    .getMethod("setServerNames", List.class)
                    .invoke(params, Collections.singletonList(sniHostName));
            params.setEndpointIdentificationAlgorithm("HTTPS");
            sslSocket.setSSLParameters(params);
        } catch (Throwable ignored) {
            // Android API 21-23 Conscrypt derives SNI automatically from createSocket(raw, host, port, true)
        }

        sslSocket.startHandshake();
        this.socket = sslSocket;
        this.in = new BufferedInputStream(sslSocket.getInputStream(), 16384);
        this.out = new BufferedOutputStream(sslSocket.getOutputStream(), 16384);
    }

    private BsonDoc runHello() throws IOException {
        BsonDoc clientInfo = new BsonDoc()
                .put("application", new BsonDoc("name", "MediTrack"))
                .put("driver", new BsonDoc("name", "MediTrackAndroidMongo").put("version", "1.0"))
                .put("os", new BsonDoc("type", "Android"));

        BsonDoc cmd = new BsonDoc()
                .put("hello", 1)
                .put("client", clientInfo)
                .put("$db", "admin");

        if (!username.isEmpty()) {
            cmd.put("saslSupportedMechs", authSource + "." + username);
        }
        return sendRawOpMsg(cmd);
    }

    private void authenticateScram(BsonDoc helloResp) throws IOException {
        if (username.isEmpty()) {
            return;
        }
        boolean useSha256 = false;
        List<Object> mechs = helloResp != null ? helloResp.getList("saslSupportedMechs") : null;
        if (mechs != null) {
            for (Object m : mechs) {
                if ("SCRAM-SHA-256".equals(String.valueOf(m))) {
                    useSha256 = true;
                    break;
                }
            }
        } else {
            useSha256 = true;
        }

        String mechanism = useSha256 ? "SCRAM-SHA-256" : "SCRAM-SHA-1";
        byte[] nonceBytes = new byte[24];
        secureRandom.nextBytes(nonceBytes);
        String clientNonce = Base64Codec.encode(nonceBytes);

        String escapedUser = username.replace("=", "=3D").replace(",", "=2C");
        String clientFirstBare = "n=" + escapedUser + ",r=" + clientNonce;
        String clientFirstMsg = "n,," + clientFirstBare;

        BsonDoc saslStart = new BsonDoc()
                .put("saslStart", 1)
                .put("mechanism", mechanism)
                .put("payload", new BsonDoc.BsonBinary((byte) 0, clientFirstMsg.getBytes(StandardCharsets.UTF_8)))
                .put("autoAuthorize", 1)
                .put("options", new BsonDoc("skipEmptyExchange", true))
                .put("$db", authSource);

        BsonDoc startResp = sendRawOpMsg(saslStart);
        checkOk(startResp, "saslStart");

        int conversationId = startResp.getInt("conversationId", 0);
        BsonDoc.BsonBinary serverFirstBin = startResp.getBinary("payload");
        if (serverFirstBin == null) {
            throw new IOException("Missing SCRAM server-first payload");
        }
        String serverFirstMsg = new String(serverFirstBin.data, StandardCharsets.UTF_8);

        String serverNonce = null;
        String saltB64 = null;
        int iterations = 0;
        for (String part : serverFirstMsg.split(",")) {
            if (part.startsWith("r=")) {
                serverNonce = part.substring(2);
            } else if (part.startsWith("s=")) {
                saltB64 = part.substring(2);
            } else if (part.startsWith("i=")) {
                iterations = Integer.parseInt(part.substring(2));
            }
        }
        if (serverNonce == null || !serverNonce.startsWith(clientNonce) || saltB64 == null || iterations <= 0) {
            throw new IOException("Invalid " + mechanism + " server challenge");
        }

        byte[] salt = Base64Codec.decode(saltB64);
        byte[] saltedPassword;
        byte[] clientKey;
        byte[] storedKey;
        String clientFinalWithoutProof = "c=biws,r=" + serverNonce;
        String authMessage = clientFirstBare + "," + serverFirstMsg + "," + clientFinalWithoutProof;
        byte[] authMessageBytes = authMessage.getBytes(StandardCharsets.UTF_8);
        byte[] clientSignature;
        byte[] serverKey;
        byte[] expectedServerSig;

        if (useSha256) {
            String normalizedPwd = Normalizer.normalize(password, Normalizer.Form.NFKC);
            saltedPassword = PasswordHasher.pbkdf2HmacSha256(
                    normalizedPwd.getBytes(StandardCharsets.UTF_8), salt, iterations, 32);
            clientKey = PasswordHasher.hmacSha256(saltedPassword, "Client Key".getBytes(StandardCharsets.UTF_8));
            storedKey = PasswordHasher.sha256(clientKey);
            clientSignature = PasswordHasher.hmacSha256(storedKey, authMessageBytes);
            serverKey = PasswordHasher.hmacSha256(saltedPassword, "Server Key".getBytes(StandardCharsets.UTF_8));
            expectedServerSig = PasswordHasher.hmacSha256(serverKey, authMessageBytes);
        } else {
            // MongoDB SCRAM-SHA-1 uses hex(MD5(user + ":mongo:" + password)) as PBKDF2 password input
            String mongoDigest = md5Hex(username + ":mongo:" + password);
            saltedPassword = pbkdf2HmacSha1(
                    mongoDigest.getBytes(StandardCharsets.UTF_8), salt, iterations, 20);
            clientKey = hmacSha1(saltedPassword, "Client Key".getBytes(StandardCharsets.UTF_8));
            storedKey = sha1(clientKey);
            clientSignature = hmacSha1(storedKey, authMessageBytes);
            serverKey = hmacSha1(saltedPassword, "Server Key".getBytes(StandardCharsets.UTF_8));
            expectedServerSig = hmacSha1(serverKey, authMessageBytes);
        }

        byte[] clientProof = xor(clientKey, clientSignature);
        String clientFinalMsg = clientFinalWithoutProof + ",p=" + Base64Codec.encode(clientProof);

        BsonDoc saslContinue = new BsonDoc()
                .put("saslContinue", 1)
                .put("conversationId", conversationId)
                .put("payload", new BsonDoc.BsonBinary((byte) 0, clientFinalMsg.getBytes(StandardCharsets.UTF_8)))
                .put("$db", authSource);

        BsonDoc contResp = sendRawOpMsg(saslContinue);
        checkOk(contResp, "saslContinue");

        BsonDoc.BsonBinary serverFinalBin = contResp.getBinary("payload");
        if (serverFinalBin == null) {
            throw new IOException("Missing SCRAM server-final payload");
        }
        String serverFinalMsg = new String(serverFinalBin.data, StandardCharsets.UTF_8);
        String serverVerifierB64 = null;
        for (String part : serverFinalMsg.split(",")) {
            if (part.startsWith("v=")) {
                serverVerifierB64 = part.substring(2);
            }
        }
        if (serverVerifierB64 == null
                || !MessageDigest.isEqual(expectedServerSig, Base64Codec.decode(serverVerifierB64))) {
            throw new IOException(mechanism + " server signature verification failed");
        }

        if (!contResp.getBoolean("done", false)) {
            BsonDoc finalContinue = new BsonDoc()
                    .put("saslContinue", 1)
                    .put("conversationId", conversationId)
                    .put("payload", new BsonDoc.BsonBinary((byte) 0, new byte[0]))
                    .put("$db", authSource);
            BsonDoc finalResp = sendRawOpMsg(finalContinue);
            checkOk(finalResp, "saslContinue-final");
        }
    }

    private static byte[] pbkdf2HmacSha1(byte[] password, byte[] salt, int iterations, int dkLen) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(password, "HmacSHA1"));
            int hLen = mac.getMacLength();
            int blocks = (dkLen + hLen - 1) / hLen;
            byte[] derived = new byte[blocks * hLen];
            byte[] intBlock = new byte[4];

            for (int block = 1; block <= blocks; block++) {
                intBlock[0] = (byte) (block >>> 24);
                intBlock[1] = (byte) (block >>> 16);
                intBlock[2] = (byte) (block >>> 8);
                intBlock[3] = (byte) block;

                mac.update(salt);
                mac.update(intBlock);
                byte[] u = mac.doFinal();
                byte[] t = u.clone();

                for (int i = 1; i < iterations; i++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < hLen; j++) {
                        t[j] ^= u[j];
                    }
                }
                System.arraycopy(t, 0, derived, (block - 1) * hLen, hLen);
            }
            if (derived.length == dkLen) return derived;
            byte[] res = new byte[dkLen];
            System.arraycopy(derived, 0, res, 0, dkLen);
            return res;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 unavailable", e);
        }
    }

    private static byte[] hmacSha1(byte[] key, byte[] msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            return mac.doFinal(msg);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 unavailable", e);
        }
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    private static String md5Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    // ==================== WIRE PROTOCOL (OP_MSG) ====================

    private BsonDoc sendRawOpMsg(BsonDoc command) throws IOException {
        byte[] docBytes = BsonCodec.encode(command);
        // Header (16) + flagBits (4) + section kind (1) + BSON doc
        int totalLength = 16 + 4 + 1 + docBytes.length;
        int reqId = requestIdCounter.getAndIncrement();

        ByteArrayOutputStream packet = new ByteArrayOutputStream(totalLength);
        BsonCodec.writeInt32LE(packet, totalLength);
        BsonCodec.writeInt32LE(packet, reqId);
        BsonCodec.writeInt32LE(packet, 0);
        BsonCodec.writeInt32LE(packet, OP_MSG);
        BsonCodec.writeInt32LE(packet, 0); // flagBits = 0
        packet.write(0x00); // Section kind 0: Body
        packet.write(docBytes);

        out.write(packet.toByteArray());
        out.flush();

        // Read response header (16 bytes)
        byte[] header = readFully(in, 16);
        int respLength = BsonCodec.readInt32LE(header, 0);
        int respOpCode = BsonCodec.readInt32LE(header, 12);
        if (respLength < 21 || respLength > 48 * 1024 * 1024) {
            throw new IOException("Invalid MongoDB response length: " + respLength);
        }
        if (respOpCode != OP_MSG) {
            throw new IOException("Unexpected MongoDB opcode: " + respOpCode);
        }

        byte[] body = readFully(in, respLength - 16);
        int flagBits = BsonCodec.readInt32LE(body, 0);
        boolean hasChecksum = (flagBits & 1) != 0;
        int limit = hasChecksum ? (body.length - 4) : body.length;

        int[] pos = new int[]{4};
        BsonDoc primaryDoc = null;
        while (pos[0] < limit) {
            byte kind = body[pos[0]++];
            if (kind == 0) {
                BsonDoc doc = BsonCodec.decodeDocument(body, pos);
                if (primaryDoc == null) {
                    primaryDoc = doc;
                }
            } else if (kind == 1) {
                int sectionSize = BsonCodec.readInt32LE(body, pos[0]);
                pos[0] += sectionSize;
            } else {
                throw new IOException("Unknown OP_MSG section kind: " + kind);
            }
        }
        if (primaryDoc == null) {
            throw new IOException("Empty OP_MSG response from MongoDB Atlas");
        }
        return primaryDoc;
    }

    private static byte[] readFully(InputStream input, int length) throws IOException {
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(buf, offset, length - offset);
            if (read < 0) {
                throw new EOFException("MongoDB connection closed unexpectedly");
            }
            offset += read;
        }
        return buf;
    }

    private static void checkOk(BsonDoc resp, String opName) throws IOException {
        double ok = resp.getDouble("ok", 0.0);
        if (ok != 1.0) {
            int code = resp.getInt("code", -1);
            String codeName = resp.getString("codeName", "");
            String errmsg = resp.getString("errmsg", "MongoDB command failed: " + opName);
            throw new MongoCommandException(code, codeName, errmsg);
        }
    }

    /**
     * Executes a command against the configured database with automatic reconnect and 1x retry
     * on transient socket drop or primary stepdown.
     */
    public synchronized BsonDoc runCommand(BsonDoc command) throws IOException {
        if (!command.containsKey("$db")) {
            command.put("$db", databaseName);
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                ensureConnected();
                BsonDoc resp = sendRawOpMsg(command);
                checkOk(resp, "command");
                return resp;
            } catch (MongoCommandException mce) {
                // Retry once on primary stepdown / not writable primary errors
                boolean retryablePrimary = mce.code == 10107 || mce.code == 13435 || mce.code == 13436
                        || mce.code == 189 || mce.code == 91;
                if (attempt == 0 && retryablePrimary) {
                    closeQuietly();
                    connectedHostPort = null;
                    continue;
                }
                throw mce;
            } catch (IOException ioe) {
                closeQuietly();
                if (attempt == 0) {
                    continue;
                }
                throw ioe;
            }
        }
        throw new IOException("MongoDB command failed after retry");
    }

    // ==================== HIGH-LEVEL CRUD OPERATIONS ====================

    public synchronized boolean ping() throws IOException {
        BsonDoc resp = runCommand(new BsonDoc("ping", 1));
        return resp.getDouble("ok", 0.0) == 1.0;
    }

    public synchronized void ensureIndexes() {
        if (indexesEnsured) {
            return;
        }
        try {
            // Unique email index on users
            BsonDoc userIdx = new BsonDoc()
                    .put("key", new BsonDoc("email", 1))
                    .put("name", "idx_users_email_unique")
                    .put("unique", true);
            runCommand(new BsonDoc()
                    .put("createIndexes", MongoConfig.COLLECTION_USERS)
                    .put("indexes", Collections.singletonList(userIdx)));

            // user_id index on medicines
            BsonDoc medIdx = new BsonDoc()
                    .put("key", new BsonDoc("user_id", 1))
                    .put("name", "idx_medicines_user_id");
            runCommand(new BsonDoc()
                    .put("createIndexes", MongoConfig.COLLECTION_MEDICINES)
                    .put("indexes", Collections.singletonList(medIdx)));

            // user_id index on prescriptions
            BsonDoc rxIdx = new BsonDoc()
                    .put("key", new BsonDoc("user_id", 1))
                    .put("name", "idx_prescriptions_user_id");
            runCommand(new BsonDoc()
                    .put("createIndexes", MongoConfig.COLLECTION_PRESCRIPTIONS)
                    .put("indexes", Collections.singletonList(rxIdx)));

            // user_id indexes on dose_logs, vitals, appointments, water_logs
            String[] userScopedCollections = new String[]{
                    MongoConfig.COLLECTION_DOSE_LOGS,
                    MongoConfig.COLLECTION_VITALS,
                    MongoConfig.COLLECTION_APPOINTMENTS,
                    MongoConfig.COLLECTION_WATER_LOGS
            };
            for (String col : userScopedCollections) {
                BsonDoc idx = new BsonDoc()
                        .put("key", new BsonDoc("user_id", 1))
                        .put("name", "idx_" + col + "_user_id");
                runCommand(new BsonDoc()
                        .put("createIndexes", col)
                        .put("indexes", Collections.singletonList(idx)));
            }

            indexesEnsured = true;
        } catch (Exception ignored) {
            // Non-fatal if index already exists with different options
        }
    }

    public synchronized BsonDoc findOne(String collection, BsonDoc filter) throws IOException {
        BsonDoc cmd = new BsonDoc()
                .put("find", collection)
                .put("filter", filter != null ? filter : new BsonDoc())
                .put("limit", 1);
        BsonDoc resp = runCommand(cmd);
        BsonDoc cursor = resp.getDoc("cursor");
        if (cursor == null) return null;
        List<Object> firstBatch = cursor.getList("firstBatch");
        if (firstBatch == null || firstBatch.isEmpty()) return null;
        Object first = firstBatch.get(0);
        return first instanceof BsonDoc ? (BsonDoc) first : null;
    }

    public synchronized List<BsonDoc> findAll(String collection, BsonDoc filter, BsonDoc sort) throws IOException {
        BsonDoc cmd = new BsonDoc()
                .put("find", collection)
                .put("filter", filter != null ? filter : new BsonDoc());
        if (sort != null) {
            cmd.put("sort", sort);
        }
        BsonDoc resp = runCommand(cmd);
        List<BsonDoc> results = new ArrayList<>();
        BsonDoc cursor = resp.getDoc("cursor");
        if (cursor == null) return results;

        appendBatch(results, cursor.getList("firstBatch"));
        long cursorId = cursor.getLong("id", 0L);

        while (cursorId != 0L) {
            BsonDoc getMoreCmd = new BsonDoc()
                    .put("getMore", cursorId)
                    .put("collection", collection);
            BsonDoc moreResp = runCommand(getMoreCmd);
            BsonDoc moreCursor = moreResp.getDoc("cursor");
            if (moreCursor == null) break;
            appendBatch(results, moreCursor.getList("nextBatch"));
            cursorId = moreCursor.getLong("id", 0L);
        }
        return results;
    }

    private static void appendBatch(List<BsonDoc> target, List<Object> batch) {
        if (batch == null) return;
        for (Object item : batch) {
            if (item instanceof BsonDoc) {
                target.add((BsonDoc) item);
            }
        }
    }

    public synchronized void insertOne(String collection, BsonDoc document) throws IOException {
        BsonDoc cmd = new BsonDoc()
                .put("insert", collection)
                .put("documents", Collections.singletonList(document));
        BsonDoc resp = runCommand(cmd);
        checkWriteErrors(resp);
    }

    public synchronized void upsertOne(String collection, BsonDoc filter, BsonDoc setFields) throws IOException {
        BsonDoc updateSpec = new BsonDoc()
                .put("q", filter)
                .put("u", new BsonDoc("$set", setFields))
                .put("upsert", true);
        BsonDoc cmd = new BsonDoc()
                .put("update", collection)
                .put("updates", Collections.singletonList(updateSpec));
        BsonDoc resp = runCommand(cmd);
        checkWriteErrors(resp);
    }

    public synchronized void updateOne(String collection, BsonDoc filter, BsonDoc setFields) throws IOException {
        BsonDoc updateSpec = new BsonDoc()
                .put("q", filter)
                .put("u", new BsonDoc("$set", setFields))
                .put("upsert", false);
        BsonDoc cmd = new BsonDoc()
                .put("update", collection)
                .put("updates", Collections.singletonList(updateSpec));
        BsonDoc resp = runCommand(cmd);
        checkWriteErrors(resp);
    }

    public synchronized void deleteOne(String collection, BsonDoc filter) throws IOException {
        BsonDoc deleteSpec = new BsonDoc()
                .put("q", filter)
                .put("limit", 1);
        BsonDoc cmd = new BsonDoc()
                .put("delete", collection)
                .put("deletes", Collections.singletonList(deleteSpec));
        BsonDoc resp = runCommand(cmd);
        checkWriteErrors(resp);
    }

    public synchronized void deleteMany(String collection, BsonDoc filter) throws IOException {
        BsonDoc deleteSpec = new BsonDoc()
                .put("q", filter)
                .put("limit", 0);
        BsonDoc cmd = new BsonDoc()
                .put("delete", collection)
                .put("deletes", Collections.singletonList(deleteSpec));
        BsonDoc resp = runCommand(cmd);
        checkWriteErrors(resp);
    }

    private static void checkWriteErrors(BsonDoc resp) throws IOException {
        List<Object> writeErrors = resp.getList("writeErrors");
        if (writeErrors != null && !writeErrors.isEmpty()) {
            Object first = writeErrors.get(0);
            if (first instanceof BsonDoc) {
                BsonDoc err = (BsonDoc) first;
                throw new MongoCommandException(
                        err.getInt("code", -1),
                        "WriteError",
                        err.getString("errmsg", "MongoDB write error")
                );
            }
            throw new IOException("MongoDB write error");
        }
    }

    public synchronized void closeQuietly() {
        if (socket != null) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
            socket = null;
        }
        in = null;
        out = null;
    }
}
