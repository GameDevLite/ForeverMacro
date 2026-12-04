import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Dependency-free, deliberately restricted IPF YAML template substitution.
 * Run: java InlineIpfTemplates.java --input api.yaml --output api-inline.yaml
 * Templates are embedded in this file. Use --templates to inspect them.
 */
public class InlineIpfTemplates {
    static final String VERSION = "2.2.0";
    static final Set<String> METHODS = Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");
    static final Set<String> PARAMS = Set.of("clientId", "clientSecret", "AF-TrackingId", "AF-SystemId", "AF-EndUserId");
    static final Set<String> HEADERS = Set.of("AF-TrackingId", "AF-SystemId", "AF-EndUserId", "AF-ResponseTime");
    static final Set<String> RESPONSES = Set.of("400", "401", "404", "405", "406", "408", "409", "415", "429", "500", "502", "504");
    static final Pattern REFERENCE = Pattern.compile("^exchange_modules/(?:[^/#]+/)*ipf-api-common-oas/([^/#]+)/([^/#]+)#/components/(parameters|headers|responses)/([^/#]+)$");
    static final Map<String, String> TITLES = Map.ofEntries(
        Map.entry("400", "Bad Request"),
        Map.entry("404", "Not Found"),
        Map.entry("405", "Method Not Allowed"),
        Map.entry("406", "Not Acceptable"),
        Map.entry("408", "Request Timeout"),
        Map.entry("409", "Conflict"),
        Map.entry("415", "Unsupported Media Type"),
        Map.entry("429", "Too Many Requests"),
        Map.entry("500", "Internal Server Error"),
        Map.entry("502", "Bad Gateway"),
        Map.entry("504", "Gateway Timeout"));
    static final String END_USER = "Identifies the calling enduser as authenticated by the calling system. Should only be used for tracing not authorization.";

    record Field(String key, String value, String comment, boolean sequence, int indent) {}
    record Frame(String key, int indent, String value, int line) {}
    record Site(int line, int indent, boolean sequence, String kind, String name, String reference, String comment, int parentIndent) {}
    record Result(String text, List<String> changes) {}

    static IllegalArgumentException error(String message) { return new IllegalArgumentException(message); }

    static String parameter(String name) {
        String header = switch (name) { case "clientId" -> "client_id"; case "clientSecret" -> "client_secret"; default -> name; };
        String description = switch (name) {
            case "clientId" -> "The client ID identifying the calling client. Used for analytics and authentication.";
            case "clientSecret" -> "The client secret authenticating that the calling client is whom it say it is.";
            case "AF-TrackingId" -> "Used to track a request between systems. Must be created by the originating system and forwarded by all parties. The format is a GUID.";
            case "AF-SystemId" -> "Unique identifier for the initiating requestor. Persists through the entire transaction.";
            case "AF-EndUserId" -> END_USER;
            default -> throw error("No parameter template: " + name);
        };
        return "name: " + header + "\nin: header\ndescription: " + description + "\n"
            + (name.equals("AF-EndUserId") ? "" : "required: true\n") + "schema:\n  type: string";
    }
    static String header(String name) {
        return switch (name) {
            case "AF-TrackingId" -> "schema:\n  type: string";
            case "AF-SystemId" -> "description: Unique identifier for the responding system.\nschema:\n  type: string";
            case "AF-EndUserId" -> "description: " + END_USER + "\nschema:\n  type: string\n  x-amf-required: false";
            case "AF-ResponseTime" -> "description: The time it took for the system to process the request in milliseconds.\nschema:\n  type: integer";
            default -> throw error("No response-header template: " + name);
        };
    }
    static String response(String code) {
        if (code.equals("401")) return """
            description: If client ID or secret is missing or the wrong combination of client ID or secret is given
            content:
              application/json:
                schema:
                  $ref: '#/components/schemas/ipfSimpleError'
            x-amf-mediaType: application/json""";
        if (!TITLES.containsKey(code)) throw error("No response template: " + code);
        StringBuilder text = new StringBuilder("description: " + TITLES.get(code) + "\nheaders:\n");
        for (String name : List.of("AF-TrackingId", "AF-ResponseTime", "AF-SystemId", "AF-EndUserId")) {
            text.append("  ").append(name).append(":\n");
            text.append("    $ref: '#/components/headers/").append(name).append("'\n");
        }
        return text + "content:\n  application/json:\n    schema:\n      $ref: '#/components/schemas/ipfBaseError'\nx-amf-mediaType: application/json";
    }

    static String responseName(String code) {
        return switch (code) {
            case "401" -> "ipfUnauthorized";
            default -> "ipf" + Arrays.stream(TITLES.get(code).split(" ")).reduce("", String::concat);
        };
    }
    static String schema(String name) {
        return switch (name) {
            case "ipfSimpleError" -> """
                required:
                  - description
                  - error
                type: object
                properties:
                  error:
                    type: string
                  description:
                    type: string
                description: This is used by client_id enforcement policy
                example:
                  error: missing_client_secret
                  description: client_secret is missing""";
            case "ipfBaseError" -> """
                required:
                  - message
                type: object
                properties:
                  error_id:
                    type: string
                    description: Identifies the request that this response belongs to. This should be the same id as the one sent in the AF-TrackingId header.
                  message:
                    type: string
                    description: A message describing the error in a way that is usable for the caller and provide help on how they should solve it.
                  cause:
                    type: object
                    properties:
                      system:
                        type: string
                        description: Name or identity of the system or component where the error occured.
                      code:
                        type: string
                        description: Optional error or status code from the original system.
                      message:
                        type: string
                        description: The original error message from the original system.
                      error:
                        type: object
                        description: The original error from the original system. This field is intended to be used as an extension point and can contain any JSON type
                    description: Optional information about the cause of the error. This can be information from the backend system.
                description: A base definition for error messages on the IPF platform. All APIs SHOULD conform to this definition. This definition can be extended if needed, either by subclassing and adding extra fields/structures or by adding additional information in the cause.error field.
                example:
                  error_id: Same value as AF-TrackingId
                  message: General error message describing the problem.
                  cause:
                    system: System that generated the error
                    code: Error code from the original system
                    message: Error text from the original system
                    error:
                      example: Original error details""";
            default -> throw error("Unknown schema: " + name);
        };
    }
    static void requireComponent(Map<String, String> needed, String kind, String name) {
        String key = kind + "/" + name;
        if (needed.containsKey(key)) return;
        String body = switch (kind) {
            case "parameters" -> parameter(name);
            case "headers" -> header(name);
            case "schemas" -> schema(name);
            default -> response(name);
        };
        needed.put(key, body);
        if (kind.equals("responses")) {
            requireComponent(needed, "schemas", name.equals("401") ? "ipfSimpleError" : "ipfBaseError");
            if (!name.equals("401")) for (String h : new TreeSet<>(HEADERS)) requireComponent(needed, "headers", h);
        }
    }
    record Block(int start, int end, int indent, String value) {}
    static int blockEnd(List<String> lines, int start, int indentation) {
        for (int i = start + 1; i < lines.size(); i++)
            if (!insignificant(lines.get(i)) && indent(lines.get(i)) <= indentation) return i;
        return lines.size();
    }
    static Map<String, Block> children(List<String> lines, int start, int end, int parentIndent) {
        Map<String, Block> result = new LinkedHashMap<>();
        Integer childIndent = null;
        for (int i = start; i < end;) {
            if (insignificant(lines.get(i))) { i++; continue; }
            Field f = field(lines.get(i));
            if (f == null || f.sequence || f.indent <= parentIndent) throw error("Use block mappings for components (line " + (i + 1) + ").");
            if (childIndent == null) childIndent = f.indent;
            if (f.indent != childIndent) throw error("Inconsistent components indentation at line " + (i + 1));
            int limit = Math.min(end, blockEnd(lines, i, f.indent));
            if (result.put(f.key, new Block(i, limit, f.indent, f.value)) != null) throw error("Duplicate component key: " + f.key);
            i = limit;
        }
        return result;
    }
    static List<String> canonical(List<String> lines) {
        // Conservative equality: ignore blank/comment lines and common indentation.
        // Do not guess equivalence of reordered fields, aliases or flow syntax.
        List<String> nonempty = lines.stream().filter(s -> !insignificant(s)).toList();
        int base = nonempty.stream().mapToInt(InlineIpfTemplates::indent).min().orElse(0);
        return nonempty.stream().map(s -> s.substring(base).stripTrailing()).toList();
    }
    static String mergeComponents(String input, Map<String, String> needed, String newline, List<String> changes) {
        if (needed.isEmpty()) return input;
        List<String> lines = new ArrayList<>(Arrays.asList(input.split("\\r?\\n", -1)));
        Block root = null;
        int scalar = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (insignificant(line)) continue;
            int ind = indent(line);
            if (scalar >= 0 && ind > scalar) continue;
            scalar = -1;
            Field f = field(i == 0 ? line.replaceFirst("^\\ufeff", "") : line);
            if (f != null && blockScalar(f.value)) scalar = f.indent;
            if (f != null && !f.sequence && f.indent == 0 && f.key.equals("components")) {
                if (root != null) throw error("Duplicate components section.");
                root = new Block(i, blockEnd(lines, i, 0), 0, f.value);
            }
        }
        Map<String, Block> sections = root == null || root.value.equals("{}") ? Map.of() : children(lines, root.start + 1, root.end, 0);
        if (root != null && !root.value.isEmpty() && !root.value.equals("{}")) throw error("components must be a block mapping or {}.");
        Map<String, List<String>> additions = new LinkedHashMap<>();
        for (var entry : needed.entrySet()) {
            String[] parts = entry.getKey().split("/", 2);
            String section = parts[0], sourceName = parts[1];
            String name = section.equals("responses") ? responseName(sourceName) : sourceName;
            Block group = sections.get(section);
            if (group != null && !group.value.isEmpty() && !group.value.equals("{}")) throw error("components." + section + " must be a block mapping or {}.");
            Map<String, Block> existing = group == null || group.value.equals("{}") ? Map.of() : children(lines, group.start + 1, group.end, group.indent);
            Block found = existing.get(name);
            if (found != null) {
                List<String> actual = new ArrayList<>();
                if (!found.value.isEmpty()) actual.add(found.value);
                actual.addAll(lines.subList(found.start + 1, found.end));
                if (!canonical(actual).equals(canonical(Arrays.asList(entry.getValue().split("\n")))))
                    throw error("Component conflict: components." + section + "." + name + ". Existing definition differs or cannot be proven identical; nothing was overwritten.");
                continue;
            }
            int entryIndent = !existing.isEmpty() ? existing.values().iterator().next().indent : group != null ? group.indent + 2 : sections.isEmpty() ? 4 : sections.values().iterator().next().indent + 2;
            List<String> block = additions.computeIfAbsent(section, k -> new ArrayList<>());
            block.add(" ".repeat(entryIndent) + name + ":");
            for (String s : entry.getValue().split("\n")) block.add(" ".repeat(entryIndent + 2) + s);
            changes.add("Added components." + section + "." + name);
        }
        TreeMap<Integer, List<String>> insertions = new TreeMap<>(Comparator.reverseOrder());
        if (root == null) {
            int position = lines.size();
            while (position > 0 && (lines.get(position - 1).isBlank() || lines.get(position - 1).strip().equals("..."))) position--;
            List<String> block = new ArrayList<>(List.of("components:"));
            for (String section : List.of("schemas", "parameters", "headers", "responses")) if (additions.containsKey(section)) {
                block.add("  " + section + ":"); block.addAll(additions.get(section));
            }
            if (position > 0 && !lines.get(position - 1).isEmpty()) block.addFirst("");
            lines.addAll(position, block);
        } else {
            if (root.value.equals("{}")) lines.set(root.start, "components:" + commentSuffix(lines.get(root.start)));
            for (var entry : additions.entrySet()) {
                Block group = sections.get(entry.getKey());
                int position = group == null ? root.end : group.start + 1;
                if (group == null) while (position > root.start + 1 && lines.get(position - 1).isBlank()) position--;
                List<String> block = insertions.computeIfAbsent(position, k -> new ArrayList<>());
                if (group == null) block.add(" ".repeat(sections.isEmpty() ? 2 : sections.values().iterator().next().indent) + entry.getKey() + ":");
                else if (group.value.equals("{}")) lines.set(group.start, " ".repeat(group.indent) + entry.getKey() + ":" + commentSuffix(lines.get(group.start)));
                block.addAll(entry.getValue());
            }
            for (var insertion : insertions.entrySet()) lines.addAll(insertion.getKey(), insertion.getValue());
        }
        String result = String.join(newline, lines);
        return result;
    }
    static String commentSuffix(String line) { Field f = field(line); return f.comment.isEmpty() ? "" : " " + f.comment; }

    static int indent(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') i++;
        if (i < line.length() && line.charAt(i) == '\t') throw error("Tabs in YAML indentation are not supported.");
        return i;
    }
    static boolean insignificant(String line) { return line.isBlank() || line.stripLeading().startsWith("#"); }
    static int quotedEnd(String text, int start) {
        char quote = text.charAt(start);
        for (int i = start + 1; i < text.length(); i++) {
            if (quote == '"' && text.charAt(i) == '\\') { i++; continue; }
            if (text.charAt(i) == quote) {
                if (quote == '\'' && i + 1 < text.length() && text.charAt(i + 1) == '\'') { i++; continue; }
                return i;
            }
        }
        throw error("Unterminated quoted YAML token: " + text);
    }
    static String unquote(String token) {
        token = token.strip();
        if (token.startsWith("'")) {
            if (quotedEnd(token, 0) != token.length() - 1) throw error("Unsupported quoted token: " + token);
            return token.substring(1, token.length() - 1).replace("''", "'");
        }
        if (token.startsWith("\"")) {
            if (quotedEnd(token, 0) != token.length() - 1 || token.contains("\\")) throw error("Escaped double-quoted structural keys/references are not supported: " + token);
            return token.substring(1, token.length() - 1);
        }
        return token;
    }
    static String[] valueAndComment(String value) {
        if (value.startsWith("'") || value.startsWith("\"")) {
            int end = quotedEnd(value, 0);
            String remainder = value.substring(end + 1).strip();
            if (!remainder.isEmpty() && !remainder.startsWith("#")) throw error("Unsupported text after quoted YAML scalar: " + value);
            return new String[]{value.substring(0, end + 1), remainder};
        }
        for (int i = 0; i < value.length(); i++)
            if (value.charAt(i) == '#' && (i == 0 || Character.isWhitespace(value.charAt(i - 1))))
                return new String[]{value.substring(0, i).stripTrailing(), value.substring(i)};
        return new String[]{value.stripTrailing(), ""};
    }
    static Field field(String line) {
        int indentation = indent(line);
        String body = line.substring(indentation);
        boolean sequence = body.startsWith("- ") || body.equals("-");
        if (sequence) body = body.length() == 1 ? "" : body.substring(2);
        int colon = -1;
        if (body.startsWith("'") || body.startsWith("\"")) {
            int end = quotedEnd(body, 0);
            if (end + 1 < body.length() && body.charAt(end + 1) == ':') colon = end + 1;
        } else {
            // Flow collections start with a delimiter. Braces later in a plain
            // key are valid, for example the OpenAPI path /cases/{id}.
            if (body.startsWith("{") || body.startsWith("[") || body.startsWith("? ")) return null;
            for (int i = 0; i < body.length(); i++) {
                char ch = body.charAt(i);
                if (ch == ':' && (i + 1 == body.length() || Character.isWhitespace(body.charAt(i + 1)))) { colon = i; break; }
            }
        }
        if (colon < 0) return null;
        String key = unquote(body.substring(0, colon).strip());
        String[] parts = valueAndComment(body.substring(colon + 1).stripLeading());
        return new Field(key, parts[0], parts[1], sequence, indentation);
    }
    static boolean blockScalar(String value) { return value.matches("[|>](?:[1-9][+-]?|[+-][1-9]?|)"); }
    static String kind(List<Frame> stack, boolean sequence) {
        List<String> keys = stack.stream().map(Frame::key).toList();
        if (sequence && keys.size() == 3 && keys.get(0).equals("paths") && keys.get(1).startsWith("/") && keys.get(2).equals("parameters")) return "parameters";
        if (keys.size() < 4 || !keys.get(0).equals("paths") || !keys.get(1).startsWith("/") || !METHODS.contains(keys.get(2))) return null;
        if (sequence && keys.size() == 4 && keys.get(3).equals("parameters")) return "parameters";
        if (!sequence && keys.size() == 5 && keys.get(3).equals("responses") && RESPONSES.contains(keys.get(4))) return "responses";
        if (!sequence && keys.size() == 7 && keys.get(3).equals("responses") && keys.get(5).equals("headers") && HEADERS.contains(keys.get(6))) return "headers";
        return null;
    }
    static void siblings(List<String> lines, Site site) {
        // A selected reference must be the only field in its mapping/list item.
        for (int i = site.line + 1; i < lines.size(); i++) {
            String next = lines.get(i);
            if (insignificant(next)) continue;
            int indentation = indent(next);
            if (indentation <= site.parentIndent) break;
            throw error("Selected $ref must be the only field in its object (line " + (site.line + 1) + ").");
        }
    }
    static Site site(Field f, List<Frame> stack, int line) {
        String kind = kind(stack, f.sequence);
        if (kind == null) return null;
        String reference = unquote(f.value);
        Matcher m = REFERENCE.matcher(reference);
        if (!m.matches()) {
            if (reference.contains("ipf-api-common-oas")) throw error("Unsupported library reference form at line " + (line + 1) + ": " + reference);
            return null;
        }
        String section = m.group(3), name = m.group(4);
        String expectedFile = switch (kind) { case "parameters" -> "ipf-headers.yaml"; case "headers" -> "ipf-response-headers.yaml"; default -> "ipf-response.yaml"; };
        Set<String> names = switch (kind) { case "parameters" -> PARAMS; case "headers" -> HEADERS; default -> RESPONSES; };
        if (!m.group(2).equals(expectedFile) || !section.equals(kind) || !names.contains(name)) return null;
        if (!kind.equals("parameters") && !stack.getLast().key.equals(name)) throw error("Reference name does not match its header/status key at line " + (line + 1));
        if (!m.group(1).equals(VERSION)) throw error("Unsupported library version '" + m.group(1) + "' at line " + (line + 1) + "; templates are only defined for " + VERSION);
        for (String segment : reference.substring(0, reference.indexOf('#')).split("/"))
            if (segment.equals(".") || segment.equals("..") || segment.contains("%") || segment.contains("\\")) throw error("Unsupported reference path at line " + (line + 1));
        return new Site(line, f.indent, f.sequence, kind, name, reference, f.comment, f.sequence ? f.indent : stack.getLast().indent);
    }

    public static Result transform(String input) {
        String newline = input.contains("\r\n") ? "\r\n" : "\n";
        if (input.replace("\r\n", "").contains("\r")) throw error("Standalone CR line endings are not supported.");
        List<String> lines = Arrays.asList(input.split("\\r?\\n", -1));
        List<Frame> stack = new ArrayList<>();
        Map<String, Frame> fields = new HashMap<>();
        List<Site> sites = new ArrayList<>();
        Map<String, String> needed = new LinkedHashMap<>();
        int scalarIndent = -1;
        boolean versionSeen = false;
        boolean documentStarted = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (i == 0 && line.startsWith("\ufeff")) line = line.substring(1);
            if (insignificant(line)) continue;
            int indentation = indent(line);
            if (scalarIndent >= 0) {
                if (indentation > scalarIndent) continue;
                scalarIndent = -1;
            }
            String body = line.strip();
            if (body.startsWith("%")) throw error("YAML directives are outside this script's supported format (line " + (i + 1) + ").");
            if (body.equals("---")) {
                if (documentStarted) throw error("Only one YAML document is supported.");
                documentStarted = true;
                continue;
            }
            if (body.equals("...")) {
                for (int j = i + 1; j < lines.size(); j++) if (!insignificant(lines.get(j))) throw error("Content after the YAML document end is not supported.");
                break;
            }
            documentStarted = true;
            boolean sequence = body.startsWith("- ") || body.equals("-");
            // YAML permits an indentless sequence immediately below parameters.
            while (!stack.isEmpty()) {
                Frame top = stack.getLast();
                if (top.indent < indentation || top.indent == indentation && sequence && top.key.equals("parameters")) break;
                stack.removeLast();
            }
            Field f = field(line);
            if (f == null) {
                if ((kind(stack, sequence) != null || !stack.isEmpty() && stack.getLast().key.equals("parameters")) && body.contains("$ref") && body.contains("ipf-api-common-oas"))
                    throw error("Use a standalone block-style $ref line at line " + (i + 1));
                continue;
            }
            boolean inPaths = !stack.isEmpty() && stack.getFirst().key.equals("paths");
            if ((inPaths || f.key.equals("paths")) && (Set.of("paths", "parameters", "responses", "headers").contains(f.key) || HEADERS.contains(f.key) || RESPONSES.contains(f.key)) && f.value.contains("$ref") && f.value.contains("ipf-api-common-oas"))
                throw error("Use a standalone block-style $ref line at line " + (i + 1));
            if ((inPaths || f.key.equals("paths")) && f.value.startsWith("&"))
                throw error("Anchored structures under paths are not supported (line " + (i + 1) + ").");
            if (f.indent == 0 && !f.sequence && f.key.equals("openapi")) {
                if (versionSeen || !unquote(f.value).matches("3\\.0\\.[0-9]+")) throw error("Expected one OpenAPI 3.0.x version field.");
                versionSeen = true;
            }
            if (!f.sequence && !f.key.equals("$ref")) {
                String keyPath = stack.stream().map(x -> x.line + ":" + x.key).reduce("", (a, b) -> a + "/" + b) + "/" + f.key;
                Frame previous = fields.putIfAbsent(keyPath, new Frame(f.key, f.indent, f.value, i));
                if (previous != null) throw error("Duplicate block mapping key '" + f.key + "' at line " + (i + 1));
            }
            if (f.key.equals("$ref")) {
                boolean apiSchema = !stack.isEmpty() && stack.getLast().key.equals("schema")
                    && (stack.getFirst().key.equals("paths") || stack.size() > 1 && stack.getFirst().key.equals("components") && stack.get(1).key.equals("responses"))
                    && stack.stream().noneMatch(x -> Set.of("example", "examples", "default").contains(x.key) || x.key.startsWith("x-"));
                if (apiSchema) {
                    String local = unquote(f.value);
                    for (String schemaName : List.of("ipfBaseError", "ipfSimpleError"))
                        if (local.equals("#/components/schemas/" + schemaName)) requireComponent(needed, "schemas", schemaName);
                }
                if (!f.sequence && !stack.isEmpty() && stack.getLast().key.equals("parameters") && f.value.contains("ipf-api-common-oas"))
                    throw error("Put the parameter reference on the same line as the sequence dash (line " + (i + 1) + ").");
                Site selected = site(f, stack, i);
                if (selected != null) {
                    for (Frame ancestor : stack) if (!ancestor.value.isEmpty()) throw error("Selected reference has an unsupported inline/anchored ancestor at line " + (ancestor.line + 1));
                    if (!f.sequence) for (int j = stack.getLast().line + 1; j < i; j++)
                        if (!insignificant(lines.get(j))) throw error("Selected $ref has preceding sibling fields at line " + (i + 1));
                    sites.add(selected);
                }
            }
            if (f.sequence && !f.key.equals("$ref")) stack.add(new Frame("[]", f.indent, "", i));
            if (blockScalar(f.value)) {
                scalarIndent = f.indent + (f.sequence ? 2 : 0);
            } else if (f.value.isEmpty()) {
                stack.add(new Frame(f.key, f.indent + (f.sequence ? 2 : 0), f.value, i));
            }
        }
        if (!versionSeen) throw error("Expected an OpenAPI 3.0.x document with a block-style openapi field.");
        Map<Integer, String> replacements = new HashMap<>();
        List<String> changes = new ArrayList<>();
        for (Site site : sites) {
            siblings(lines, site);
            requireComponent(needed, site.kind, site.name);
            String componentName = site.kind.equals("responses") ? responseName(site.name) : site.name;
            String template = "$ref: '#/components/" + site.kind + "/" + componentName + "'";
            List<String> inserted = new ArrayList<>();
            if (!site.comment.isEmpty()) inserted.add(" ".repeat(site.indent) + site.comment);
            String[] block = template.split("\n");
            for (int j = 0; j < block.length; j++) inserted.add(" ".repeat(site.indent) + (site.sequence ? j == 0 ? "- " : "  " : "") + block[j]);
            replacements.put(site.line, String.join(newline, inserted));
            changes.add("Line " + (site.line + 1) + ": " + site.reference);
        }
        List<String> output = new ArrayList<>(lines);
        for (var entry : replacements.entrySet()) output.set(entry.getKey(), entry.getValue());
        String result = mergeComponents(String.join(newline, output), needed, newline, changes);
        return new Result(result, List.copyOf(changes));
    }

    static void templates() {
        System.out.println("Template profile " + VERSION);
        for (String name : List.of("ipfBaseError", "ipfSimpleError")) System.out.println("\n# Schema: " + name + "\n" + schema(name));
        for (String name : new TreeSet<>(PARAMS)) System.out.println("\n# Parameter: " + name + "\n" + parameter(name));
        for (String name : new TreeSet<>(HEADERS)) System.out.println("\n# Response header: " + name + "\n" + header(name));
        for (String code : new TreeSet<>(RESPONSES)) {
            System.out.println("\n# Response: " + code + "\n" + response(code));
        }
    }
    static void usage() {
        System.out.println("""
            Java 25; no external libraries or compilation step required.
            java InlineIpfTemplates.java --input api.yaml --dry-run
            java InlineIpfTemplates.java --input api.yaml --output api-inline.yaml
            java InlineIpfTemplates.java --templates
            Output must be a new file beside input. Templates support library version 2.2.0.
            """);
    }
    static void run(String[] args) throws IOException {
        Map<String, String> options = new HashMap<>();
        boolean dry = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--templates")) { templates(); return; }
            if (arg.equals("--help") || arg.equals("-h")) { usage(); return; }
            if (arg.equals("--dry-run")) { dry = true; continue; }
            if (!Set.of("--input", "--output").contains(arg) || i + 1 == args.length || args[i + 1].startsWith("--")) throw error("Unknown option or missing value: " + arg);
            if (options.put(arg, args[++i]) != null) throw error("Duplicate option: " + arg);
        }
        if (!options.containsKey("--input") || !dry && !options.containsKey("--output")) throw error("Provide --input and either --output or --dry-run. Use --help for usage.");
        Path input = Path.of(options.get("--input")).toAbsolutePath().normalize();
        Path output = options.containsKey("--output") ? Path.of(options.get("--output")).toAbsolutePath().normalize() : null;
        if (input.equals(output)) throw error("Input and output must be different files.");
        if (output != null && !output.getParent().equals(input.getParent())) throw error("Output must be beside input to preserve existing relative references.");
        if (!dry && output != null && Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw error("Output already exists: " + output);
        Result result = transform(Files.readString(input, StandardCharsets.UTF_8));
        if (!dry) Files.writeString(output, result.text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        System.out.printf("%s: %d change(s).%n", dry ? "Dry run" : "Completed", result.changes.size());
        for (String change : result.changes) System.out.println("  " + change);
    }
    public static void main(String[] args) {
        try { run(args); }
        catch (Exception e) { System.err.println("Error: " + e.getMessage()); System.exit(1); }
    }
}
