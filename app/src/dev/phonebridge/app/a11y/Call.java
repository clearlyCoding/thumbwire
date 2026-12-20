package dev.phonebridge.app.a11y;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** One in-process call to {@link Api}: the request and response shapes the helper's HTTP server used. */
final class Call {
    private Call() {}

    static class Request {
        String method, path, query;
        byte[] body = new byte[0];

        Request(String method, String pathAndQuery, byte[] body) {
            this.method = method;
            int q = pathAndQuery.indexOf('?');
            this.path = q < 0 ? pathAndQuery : pathAndQuery.substring(0, q);
            this.query = q < 0 ? null : pathAndQuery.substring(q + 1);
            if (body != null) this.body = body;
        }

        String param(String name, String dflt) {
            if (query == null) return dflt;
            for (String kv : query.split("&")) {
                int i = kv.indexOf('=');
                if (i > 0 && kv.substring(0, i).equals(name)) return kv.substring(i + 1);
            }
            return dflt;
        }
    }

    static class Response {
        int code = 200;
        String type = "application/json";
        byte[] body = new byte[0];
        Map<String, String> headers = new HashMap<>();

        static Response json(int code, JSONObject o) {
            Response r = new Response();
            r.code = code;
            r.body = o.toString().getBytes(StandardCharsets.UTF_8);
            return r;
        }
    }
}
