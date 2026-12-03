import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Dependency-free regression tests. Run: java InlineIpfTemplatesTest.java */
public class InlineIpfTemplatesTest {
    static int passed;
    static final String BASE = "exchange_modules/example/ipf-api-common-oas/2.2.0/";
    @FunctionalInterface interface Check { void run() throws Exception; }
    static void test(String name, Check check) throws Exception { check.run(); passed++; System.out.println("PASS: " + name); }
    static void require(boolean value) { if (!value) throw new AssertionError("Condition was false"); }
    static void equal(Object a, Object b) { if (!Objects.equals(a, b)) throw new AssertionError("Expected " + b + ", got " + a); }
    static void rejects(Check check, String message) throws Exception {
        try { check.run(); }
        catch (Exception e) { if (Objects.toString(e.getMessage(), "").contains(message)) return; throw e; }
        throw new AssertionError("Expected an error containing: " + message);
    }
    static String api(String body) {
        return "openapi: 3.0.1\ninfo: { title: Example, version: v1 }\npaths:\n  /example:\n    get:\n" + body
            + "components:\n  schemas:\n    ipfBaseError:\n      type: object\n    ipfSimpleError:\n      type: object\n";
    }
    static String parameter(String name) { return "        - $ref: " + BASE + "ipf-headers.yaml#/components/parameters/" + name + "\n"; }
    static String response(String code) { return "        '" + code + "':\n          $ref: " + BASE + "ipf-response.yaml#/components/responses/" + code + "\n"; }
    public static void main(String[] args) throws Exception {
        test("all five parameters use actual header names and preserve required differences", () -> {
            String body = "      parameters:\n";
            for (String name : List.of("clientId", "clientSecret", "AF-TrackingId", "AF-SystemId", "AF-EndUserId")) body += parameter(name);
            var result = InlineIpfTemplates.transform(api(body));
            equal(result.changes().size(), 5);
            require(result.text().contains("- name: client_id\n          in: header"));
            require(result.text().contains("- name: client_secret"));
            String endUser = result.text().substring(result.text().indexOf("- name: AF-EndUserId"), result.text().indexOf("components:"));
            require(!endUser.contains("required:"));
        });
        test("response headers are inline and use integer response time", () -> {
            String body = "      responses:\n        '200':\n          description: OK\n          headers:\n";
            for (String name : InlineIpfTemplates.HEADERS) body += "            " + name + ":\n              $ref: " + BASE + "ipf-response-headers.yaml#/components/headers/" + name + "\n";
            var r = InlineIpfTemplates.transform(api(body));
            equal(r.changes().size(), 4);
            require(r.text().contains("type: integer"));
            require(r.text().contains("schema:\n                type: string\n                x-amf-required: false"));
        });
        test("all twelve responses expand while retaining their distinct error schemas", () -> {
            String body = "      responses:\n";
            for (String code : List.of("400", "401", "404", "405", "406", "408", "409", "415", "429", "500", "502", "504")) body += response(code);
            var r = InlineIpfTemplates.transform(api(body));
            equal(r.changes().size(), 12);
            require(r.text().contains("description: Gateway Timeout"));
            require(r.text().contains("description: Too Many Requests"));
            String timeout = r.text().substring(r.text().indexOf("'408':"), r.text().indexOf("'409':"));
            String conflict = r.text().substring(r.text().indexOf("'409':"), r.text().indexOf("'415':"));
            require(timeout.contains("description: Request Timeout"));
            require(conflict.contains("description: Conflict"));
            for (String block : List.of(timeout, conflict)) {
                require(block.contains("$ref: '#/components/schemas/ipfBaseError'"));
                require(block.contains("AF-ResponseTime:"));
            }
            String unauthorized = r.text().substring(r.text().indexOf("'401':"), r.text().indexOf("'404':"));
            require(unauthorized.contains("ipfSimpleError"));
            require(!unauthorized.contains("headers:"));
        });
        test("template listing includes 408 and 409 without unavailable markers", () -> {
            var bytes = new ByteArrayOutputStream();
            PrintStream original = System.out;
            try (var capture = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
                System.setOut(capture);
                InlineIpfTemplates.run(new String[]{"--templates"});
            } finally { System.setOut(original); }
            String listing = bytes.toString(StandardCharsets.UTF_8);
            require(listing.contains("# Response: 408\ndescription: Request Timeout"));
            require(listing.contains("# Response: 409\ndescription: Conflict"));
            require(!listing.contains("unavailable"));
        });
        test("responses emit both schema refs without creating a components section", () -> {
            String input = api("      responses:\n" + response("400") + response("401"));
            input = input.substring(0, input.indexOf("components:\n"));
            var result = InlineIpfTemplates.transform(input);
            equal(result.changes().size(), 2);
            require(result.text().contains("$ref: '#/components/schemas/ipfBaseError'"));
            require(result.text().contains("$ref: '#/components/schemas/ipfSimpleError'"));
            require(!result.text().contains("components:\n"));
            require(!result.text().contains("ipfBaseError:"));
            require(!result.text().contains("ipfSimpleError:"));
            equal(InlineIpfTemplates.transform(result.text()).text(), result.text());
        });
        test("existing components remain unchanged when error schemas are absent", () -> {
            String components = "components:\n  schemas:\n    Custom:\n      type: string\n";
            String input = api("      responses:\n" + response("400") + response("401"));
            input = input.substring(0, input.indexOf("components:\n")) + components;
            var result = InlineIpfTemplates.transform(input);
            equal(result.changes().size(), 2);
            require(result.text().endsWith(components));
            require(result.text().contains("$ref: '#/components/schemas/ipfBaseError'"));
            require(result.text().contains("$ref: '#/components/schemas/ipfSimpleError'"));
        });
        test("unsupported selected library versions stop processing", () -> {
            rejects(() -> InlineIpfTemplates.transform(api("      parameters:\n" + parameter("clientId")).replace("/2.2.0/", "/9.9.9/")), "Unsupported library version");
        });
        test("second run is byte-for-byte identical", () -> {
            var first = InlineIpfTemplates.transform(api("      responses:\n" + response("400")));
            var second = InlineIpfTemplates.transform(first.text());
            equal(first.text(), second.text());
            equal(second.changes().size(), 0);
        });
        test("all text outside the reference line stays exactly unchanged", () -> {
            String input = "# leading comment\n" + api("      operationId: Custom\n      parameters:\n" + parameter("clientId") + "      description: Custom text\n");
            var r = InlineIpfTemplates.transform(input);
            int begin = input.indexOf("        - $ref:");
            int end = input.indexOf('\n', begin) + 1;
            require(r.text().startsWith(input.substring(0, begin)));
            require(r.text().endsWith(input.substring(end)));
        });
        test("existing inline parameters, schemas and unrelated refs stay unchanged", () -> {
            String input = api("      parameters:\n        - name: x-jwt-assertion\n          in: header\n          schema:\n            type: string\n" + parameter("Other")
                + "      responses:\n        '200':\n          description: OK\n          content:\n            application/json:\n              schema:\n                $ref: '#/components/schemas/ipfBaseError'\n");
            equal(InlineIpfTemplates.transform(input).text(), input);
        });
        test("multiple normal sequence entries do not cause duplicate-field errors", () -> {
            String input = api("      parameters:\n        - name: one\n          in: header\n          schema:\n            type: string\n        - name: two\n          in: header\n          schema:\n            type: string\n" + parameter("clientId"));
            equal(InlineIpfTemplates.transform(input).changes().size(), 1);
        });
        test("path-level and indentless parameter sequences work", () -> {
            String input = "openapi: 3.0.3\npaths:\n  /example:\n    parameters:\n    - $ref: " + BASE + "ipf-headers.yaml#/components/parameters/clientId\n    get:\n      responses: {}\n";
            var result = InlineIpfTemplates.transform(input);
            equal(result.changes().size(), 1);
            require(result.text().contains("    - name: client_id\n      in: header"));
        });
        test("all eight methods are inspected", () -> {
            String input = "openapi: 3.0.3\npaths:\n  /example:\n";
            for (String method : InlineIpfTemplates.METHODS) input += "    " + method + ":\n      parameters:\n" + parameter("clientId");
            equal(InlineIpfTemplates.transform(input).changes().size(), 8);
        });
        test("repeated methods under different parameterized paths remain separate", () -> {
            String input = "openapi: 3.0.3\npaths:\n";
            for (String route : List.of("/cases/{id}", "/cases/{id}/results", "/users/{userId}/cases/{caseId}")) {
                input += "  " + route + ":\n";
                for (String method : List.of("get", "post")) input += "    " + method + ":\n      parameters:\n" + parameter("clientId");
            }
            var result = InlineIpfTemplates.transform(input);
            equal(result.changes().size(), 6);
            for (String route : List.of("/cases/{id}", "/cases/{id}/results", "/users/{userId}/cases/{caseId}"))
                require(result.text().contains("  " + route + ":\n    get:\n"));
            equal(InlineIpfTemplates.transform(result.text()).text(), result.text());
        });
        test("quoted and unquoted parameterized path keys both work", () -> {
            String input = "openapi: 3.0.3\npaths:\n";
            for (String route : List.of("/plain/{id}", "'/single/{id}'", "\"/double/{id}\""))
                input += "  " + route + ":\n    get:\n      parameters:\n" + parameter("clientId");
            equal(InlineIpfTemplates.transform(input).changes().size(), 3);
        });
        test("duplicate methods within the same parameterized path are still rejected", () -> {
            String input = "openapi: 3.0.3\npaths:\n  /cases/{id}:\n    get:\n      responses: {}\n    get:\n      responses: {}\n";
            rejects(() -> InlineIpfTemplates.transform(input), "Duplicate block mapping key 'get'");
        });
        test("quoted ref keys, quoted values and trailing comments are supported", () -> {
            String input = api("      parameters:\n        - '$ref': '" + BASE + "ipf-headers.yaml#/components/parameters/clientId' # preserve me\n");
            var result = InlineIpfTemplates.transform(input);
            equal(result.changes().size(), 1);
            require(result.text().contains("# preserve me"));
        });
        test("block scalar example payloads containing refs are not interpreted", () -> {
            String literal = "      description: |\n        parameters:\n          - $ref: " + BASE + "ipf-headers.yaml#/components/parameters/clientId\n";
            String input = api(literal + "      parameters:\n" + parameter("clientId"));
            var result = InlineIpfTemplates.transform(input);
            equal(result.changes().size(), 1);
            require(result.text().contains(literal));
        });
        test("flow-style selected refs are refused rather than silently expanded", () -> {
            rejects(() -> InlineIpfTemplates.transform(api("      parameters:\n        - {$ref: '" + BASE + "ipf-headers.yaml#/components/parameters/clientId'}\n")), "standalone block-style");
            rejects(() -> InlineIpfTemplates.transform(api("      responses:\n        '400': {$ref: '" + BASE + "ipf-response.yaml#/components/responses/400'}\n")), "standalone block-style");
        });
        test("selected refs with following or preceding sibling fields are refused", () -> {
            rejects(() -> InlineIpfTemplates.transform(api("      parameters:\n" + parameter("clientId") + "          description: Override\n")), "only field");
            rejects(() -> InlineIpfTemplates.transform(api("      responses:\n        '400':\n          description: Override\n          $ref: " + BASE + "ipf-response.yaml#/components/responses/400\n")), "preceding sibling");
        });
        test("wrong context and unmatched headers are untouched", () -> {
            String input = api("      responses:\n        '200':\n          description: OK\n          headers:\n            Other:\n              $ref: " + BASE + "ipf-response-headers.yaml#/components/headers/AF-TrackingId\n")
                + "x-data:\n  parameters:\n    - $ref: " + BASE + "ipf-headers.yaml#/components/parameters/clientId\n";
            equal(InlineIpfTemplates.transform(input).text(), input);
        });
        test("CRLF, final newline and missing final newline are preserved", () -> {
            String input = api("      parameters:\n" + parameter("clientId")).replace("\n", "\r\n");
            String out = InlineIpfTemplates.transform(input).text();
            require(!java.util.regex.Pattern.compile("(?<!\\r)\\n").matcher(out).find());
            require(out.endsWith("\r\n"));
            require(!InlineIpfTemplates.transform(input.stripTrailing()).text().endsWith("\n"));
        });
        test("duplicate block keys, directives, tabs and multiple documents fail", () -> {
            rejects(() -> InlineIpfTemplates.transform("openapi: 3.0.3\npaths: {}\npaths: {}\n"), "Duplicate block mapping key");
            rejects(() -> InlineIpfTemplates.transform("%YAML 1.2\n---\nopenapi: 3.0.3\npaths: {}\n"), "directives");
            rejects(() -> InlineIpfTemplates.transform("openapi: 3.0.3\npaths:\n\t/x: {}\n"), "Tabs");
            rejects(() -> InlineIpfTemplates.transform("openapi: 3.0.3\n---\npaths: {}\n"), "one YAML document");
        });
        test("different header/status identities are refused", () -> {
            rejects(() -> InlineIpfTemplates.transform(api("      responses:\n        '400':\n          $ref: " + BASE + "ipf-response.yaml#/components/responses/401\n")), "does not match");
        });
        test("CLI requires no dependency and protects input/output", () -> {
            Path dir = Files.createTempDirectory("ipf-template-test-").toAbsolutePath().normalize();
            try {
                Path input = dir.resolve("api.yaml"), output = dir.resolve("inline.yaml");
                String original = api("      parameters:\n" + parameter("clientId"));
                Files.writeString(input, original);
                InlineIpfTemplates.run(new String[]{"--input", input.toString(), "--dry-run"});
                require(!Files.exists(output));
                InlineIpfTemplates.run(new String[]{"--input", input.toString(), "--output", output.toString()});
                require(Files.readString(output).contains("name: client_id"));
                equal(Files.readString(input), original);
                rejects(() -> InlineIpfTemplates.run(new String[]{"--input", input.toString(), "--output", output.toString()}), "already exists");
                rejects(() -> InlineIpfTemplates.run(new String[]{"--input", input.toString(), "--output", input.toString()}), "different files");
                Path failure = dir.resolve("failure.yaml");
                Files.writeString(input, api("      responses:\n" + response("408")).replace("/2.2.0/", "/9.9.9/"));
                rejects(() -> InlineIpfTemplates.run(new String[]{"--input", input.toString(), "--output", failure.toString()}), "Unsupported library version");
                require(!Files.exists(failure));
            } finally {
                Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
                if (!dir.startsWith(temp) || !dir.getFileName().toString().startsWith("ipf-template-test-")) throw new IOException("Unexpected cleanup path");
                try (var files = Files.walk(dir)) { for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file); }
            }
        });
        System.out.println("All " + passed + " tests passed.");
    }
}
