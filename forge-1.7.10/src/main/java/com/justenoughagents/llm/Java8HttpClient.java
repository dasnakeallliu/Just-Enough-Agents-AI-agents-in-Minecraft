package com.justenoughagents.llm;

import com.justenoughagents.config.JeaApiKeyStore;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Pure Java 8 HTTP/HTTPS client hardened for Minecraft 1.7.10 runtimes:
 * - Forces TLSv1.3 / TLSv1.2 with SNI (Server Name Indication) and HTTPS hostname verification.
 * - Uses a Composite X509TrustManager combining JVM default cacerts + bundled modern Root CAs
 *   (ISRG Root X1/X2, Google GTS R1/R3/R4, DigiCert G2/G3, GlobalSign, Sectigo, USERTrust)
 *   + optional user PEM certs in <gameDir>/jea_local/certs/*.pem so even legacy Java 8u51
 *   completes real, verified TLS handshakes with modern 2026 AI APIs.
 */
public final class Java8HttpClient {
    public static final class HttpResponse {
        private final int statusCode;
        private final String body;

        public HttpResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }

        public int statusCode() { return statusCode; }
        public String body() { return body; }
    }

    private static volatile SSLSocketFactory cachedSocketFactory;
    private static final Object SSL_LOCK = new Object();

    static {
        try {
            System.setProperty("https.protocols", "TLSv1.3,TLSv1.2");
            System.setProperty("jsse.enableSNIExtension", "true");
        } catch (Throwable ignored) {
        }
    }

    private Java8HttpClient() {
    }

    public static SSLSocketFactory getHardenedSocketFactory() {
        SSLSocketFactory local = cachedSocketFactory;
        if (local != null) return local;
        synchronized (SSL_LOCK) {
            if (cachedSocketFactory != null) return cachedSocketFactory;
            cachedSocketFactory = buildHardenedSocketFactory();
            return cachedSocketFactory;
        }
    }

    private static SSLSocketFactory buildHardenedSocketFactory() {
        try {
            List<X509TrustManager> managers = new ArrayList<X509TrustManager>();

            // 1. Default JVM cacerts TrustManager
            X509TrustManager jvmTm = loadDefaultTrustManager();
            if (jvmTm != null) managers.add(jvmTm);

            // 2. Bundled modern Root CAs (ISRG Root X1/X2, Google GTS, DigiCert G2/G3, etc.) + user PEMs
            KeyStore extraKs = KeyStore.getInstance(KeyStore.getDefaultType());
            extraKs.load(null, null);
            int added = 0;

            InputStream bundled = Java8HttpClient.class.getResourceAsStream("/assets/justenoughagents/certs/modern_roots.pem");
            if (bundled != null) {
                try {
                    added += loadPemStreamIntoKeyStore(bundled, extraKs, "jea_root_", added);
                } finally {
                    try { bundled.close(); } catch (IOException ignored) {}
                }
            }

            // Optional user-provided PEM certs in <gameDir>/jea_local/certs/
            try {
                Path userCertDir = JeaApiKeyStore.resolveGameDir().resolve("jea_local").resolve("certs");
                if (Files.isDirectory(userCertDir)) {
                    try (Stream<Path> walk = Files.list(userCertDir)) {
                        for (Path p : walk.toArray(Path[]::new)) {
                            String n = p.getFileName().toString().toLowerCase();
                            if (Files.isRegularFile(p) && (n.endsWith(".pem") || n.endsWith(".crt") || n.endsWith(".cer"))) {
                                try (InputStream in = Files.newInputStream(p)) {
                                    added += loadPemStreamIntoKeyStore(in, extraKs, "user_root_", added);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            if (added > 0) {
                TrustManagerFactory extraTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                extraTmf.init(extraKs);
                for (TrustManager tm : extraTmf.getTrustManagers()) {
                    if (tm instanceof X509TrustManager) {
                        managers.add((X509TrustManager) tm);
                    }
                }
            }

            SSLContext ctx;
            try {
                ctx = SSLContext.getInstance("TLSv1.3");
            } catch (Exception noTls13) {
                ctx = SSLContext.getInstance("TLSv1.2");
            }
            if (!managers.isEmpty()) {
                ctx.init(null, new TrustManager[]{new CompositeX509TrustManager(managers)}, new SecureRandom());
            } else {
                ctx.init(null, null, new SecureRandom());
            }
            return new Tls1710SocketFactory(ctx.getSocketFactory());
        } catch (Throwable fallback) {
            return (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
    }

    private static X509TrustManager loadDefaultTrustManager() {
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((KeyStore) null);
            for (TrustManager tm : tmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager) {
                    return (X509TrustManager) tm;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int loadPemStreamIntoKeyStore(InputStream in, KeyStore ks, String prefix, int startIndex) {
        int count = 0;
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certs = cf.generateCertificates(new BufferedInputStream(in));
            for (Certificate cert : certs) {
                ks.setCertificateEntry(prefix + (startIndex + count), cert);
                count++;
            }
        } catch (Throwable ignored) {
        }
        return count;
    }

    public static HttpResponse postJson(String urlStr, String jsonBody, Map<String, String> headers, int timeoutSeconds) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection) {
            ((HttpsURLConnection) conn).setSSLSocketFactory(getHardenedSocketFactory());
        }
        int timeoutMs = Math.max(5, timeoutSeconds) * 1000;
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(Math.min(timeoutMs, 20000));
        conn.setReadTimeout(timeoutMs);
        conn.setDoOutput(true);
        conn.setDoInput(true);
        conn.setUseCaches(false);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "JustEnoughAgents/1.0.1 (Minecraft 1.7.10; Java 8)");
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
        }
        byte[] payload = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(payload.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
            os.flush();
        }

        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
        String responseBody = readAllUtf8(stream);
        conn.disconnect();
        return new HttpResponse(code, responseBody);
    }

    public static String readAllUtf8(InputStream in) throws IOException {
        if (in == null) return "";
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    /**
     * Composite TrustManager: accepts a server certificate chain if ANY underlying TrustManager
     * (JVM cacerts OR bundled modern Root CAs OR user PEMs) validates it.
     */
    static final class CompositeX509TrustManager implements X509TrustManager {
        private final List<X509TrustManager> delegates;
        private final X509Certificate[] acceptedIssuers;

        CompositeX509TrustManager(List<X509TrustManager> delegates) {
            this.delegates = Collections.unmodifiableList(new ArrayList<X509TrustManager>(delegates));
            List<X509Certificate> issuers = new ArrayList<X509Certificate>();
            for (X509TrustManager tm : this.delegates) {
                X509Certificate[] arr = tm.getAcceptedIssuers();
                if (arr != null) {
                    issuers.addAll(Arrays.asList(arr));
                }
            }
            this.acceptedIssuers = issuers.toArray(new X509Certificate[0]);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            CertificateException last = null;
            for (X509TrustManager tm : delegates) {
                try {
                    tm.checkClientTrusted(chain, authType);
                    return;
                } catch (CertificateException e) {
                    last = e;
                }
            }
            throw last != null ? last : new CertificateException("No TrustManager accepted client certificate");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            CertificateException last = null;
            for (X509TrustManager tm : delegates) {
                try {
                    tm.checkServerTrusted(chain, authType);
                    return;
                } catch (CertificateException e) {
                    last = e;
                }
            }
            throw last != null ? last : new CertificateException("No TrustManager accepted server certificate");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return acceptedIssuers.clone();
        }
    }

    /**
     * SSLSocketFactory wrapper that enforces TLSv1.3 / TLSv1.2, SNI, and HTTPS hostname verification
     * on every socket created on Java 8 / 1.7.10 runtimes.
     */
    static final class Tls1710SocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;

        Tls1710SocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return configure(delegate.createSocket(s, host, port, autoClose), host);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return configure(delegate.createSocket(host, port), host);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return configure(delegate.createSocket(host, port, localHost, localPort), host);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return configure(delegate.createSocket(host, port), null);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return configure(delegate.createSocket(address, port, localAddress, localPort), null);
        }

        private static Socket configure(Socket socket, String host) {
            if (!(socket instanceof SSLSocket)) return socket;
            SSLSocket ssl = (SSLSocket) socket;
            Set<String> supported = new LinkedHashSet<String>(Arrays.asList(ssl.getSupportedProtocols()));
            List<String> enabled = new ArrayList<String>();
            if (supported.contains("TLSv1.3")) enabled.add("TLSv1.3");
            if (supported.contains("TLSv1.2")) enabled.add("TLSv1.2");
            if (!enabled.isEmpty()) {
                ssl.setEnabledProtocols(enabled.toArray(new String[0]));
            }
            try {
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                if (host != null && !host.isEmpty() && !host.matches("^[0-9.:]+$")) {
                    params.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
                }
                ssl.setSSLParameters(params);
            } catch (Throwable ignored) {
            }
            return ssl;
        }
    }
}
