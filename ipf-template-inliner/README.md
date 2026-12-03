# IPF inline templates — one Java file

Run the script locally with a full **JDK 25** installation:

```powershell
java InlineIpfTemplates.java --input 'C:\Projects\my-api\api.yaml' --dry-run
java InlineIpfTemplates.java --input 'C:\Projects\my-api\api.yaml' --output 'C:\Projects\my-api\api-inline.yaml'
```

Only `InlineIpfTemplates.java` and your input API file are required. No SnakeYAML, other external libraries, application JAR, Maven, Node.js or network access is needed. Java compiles the source in memory when it runs. The script does not read `exchange_modules` files.

Run the commands from the script's directory, or specify an absolute path to the Java file. The same commands work on Linux/macOS with their usual paths. Keep input and output beside each other to preserve existing relative references. Existing files are never overwritten, and the original API is not edited.

## Template provenance and scope

**These are photograph-derived candidate templates, not verified exports of the organization's library.** The reference profile is pinned to `ipf-api-common-oas/2.2.0` because that is the version visible in the original reference paths. Pinning the version prevents applying these templates to other versions; it does not establish that the manually edited example matches that library version. Review the templates against your approved definitions before production use.

Inspect all embedded templates without processing an API:

```powershell
java InlineIpfTemplates.java --templates
```

The following references are selected only at the listed use sites under `paths`:

| Location | File and component section | Names |
| --- | --- | --- |
| Path-level or operation-level `parameters` list | `ipf-headers.yaml#/components/parameters/…` | `clientId`, `clientSecret`, `AF-TrackingId`, `AF-SystemId`, `AF-EndUserId` |
| Named headers in operation responses | `ipf-response-headers.yaml#/components/headers/…` | `AF-TrackingId`, `AF-SystemId`, `AF-EndUserId`, `AF-ResponseTime` |
| Operation response entries | `ipf-response.yaml#/components/responses/…` | `400`, `401`, `404`, `405`, `406`, `408`, `409`, `415`, `429`, `500`, `502`, `504` |

References must begin with `exchange_modules/`, include the `ipf-api-common-oas/2.2.0/` library segment, and match the exact file, component section and name. Library IDs before that segment can vary. Header/status keys must match the referenced component name. Other component names and files are left untouched. All eight OpenAPI 3.0 HTTP methods are inspected.

`408` and `409` use the common error-response template, as requested, with descriptions `Request Timeout` and `Conflict`. Like the other common errors, they contain the four inline response headers and a reference to `ipfBaseError`. Their complete source definitions were not visible in the photographs; verify this common structure against your approved definitions if those responses differ in your library.

No missing parameters or response codes are added. Already-inline content, version fields, operation IDs, server settings, schemas and unrelated `$ref` values are preserved.

## Error-schema dependencies

The response templates keep local schema references:

- `401` uses `#/components/schemas/ipfSimpleError` and its own description/content; it does not receive the common response headers.
- The other available error-response templates use `#/components/schemas/ipfBaseError` and include the four inline response headers shown in the photographs.

The references are emitted even when the corresponding schema definitions are absent from the input. You may add `ipfBaseError` and `ipfSimpleError` manually under `components.schemas` afterward. The script does not check for their presence, create schemas, create a missing `components` section, or convert external schema references. Existing definitions are preserved. Add any missing definitions before running downstream validation or code generation that requires resolved references.

Parameter templates preserve the visible differences: `clientId` becomes `name: client_id`, `clientSecret` becomes `name: client_secret`, and `AF-EndUserId` has no explicit `required` flag. The response-header `AF-EndUserId` template places the visible `x-amf-required: false` extension inside `schema`; confirm that location against the approved source definition during review.

Unexpanded external references elsewhere in the input still require their original target files. Those files are not needed by this script itself, but may be needed by downstream validation and code generation.

## Supported text format

This is a constrained template transformer, **not a general YAML parser or OpenAPI validator**. Use it with valid OpenAPI 3.0.x input whose relevant structure follows the block-style format in the examples:

```yaml
parameters:
  - $ref: exchange_modules/example/ipf-api-common-oas/2.2.0/ipf-headers.yaml#/components/parameters/clientId
```

The parameter reference must share a line with its sequence dash. For headers and responses, `$ref` must be the only field under its containing key. Relevant structural ancestors must be block mappings. Ordinary quoted keys/reference values, inline comments, indentless parameter sequences and block-scalar descriptions are supported. Quoted and unquoted parameterized paths such as `/cases/{id}` are supported. Each path can define its own HTTP methods; repeated method names across different paths are allowed, while duplicate method keys within one path are rejected.

The script refuses detected selected flow-style references, selected sibling fields, mismatched header/status identities, unknown selected library versions, unsupported path forms, duplicate block mapping keys, tabs in indentation, YAML directives and multiple YAML documents. Anchored structures under `paths` are refused. Escaped double-quoted structural keys/reference tokens are outside the supported subset.

Opaque flow mappings, aliases, exotic YAML syntax and malformed YAML are not generally validated. Unsupported layouts can remain unprocessed; check the reported replacement count against the expected references. This script is intentionally not a replacement for a real YAML validator.

All original lines outside the selected `$ref` lines are copied unchanged. A trailing comment on a replaced line is retained immediately before the inserted block. LF/CRLF style and the presence/absence of a final newline are retained. The whole transformation is calculated before any output is written. If no replacements are found, the input text is returned byte-for-byte; repeat runs make no additional changes.

After generation, run your normal YAML/OpenAPI validation and code-generation checks. The production API/library YAML files were not provided, so production equivalence has not been verified.

## Commands and maintenance

```powershell
java InlineIpfTemplates.java --help
java InlineIpfTemplates.java --templates
java InlineIpfTemplates.java --input api.yaml --dry-run
java InlineIpfTemplates.java --input api.yaml --output api-inline.yaml
```

`--dry-run` prints the number and original line locations of selected replacements and writes no files. Exit code `0` means success, including no matches; `1` means failure. There is no separate report-file option in this version.

The allowlists, profile version and templates live near the top of the Java file. `parameter()`, `header()` and `response()` define the inserted blocks. `TITLES` uses `Map.ofEntries(Map.entry("code", "description"), ...)`, which supports more than ten entries. For a new common error response, add its code to `RESPONSES` and its description to `TITLES`. Responses that need a different structure require a separate case in `response()`, like `401`. Update templates from an approved source definition, and keep the profile version aligned with that source. This version supports one profile; changing the version constant alone does not update the template contents.

Optional tests are supplied in `InlineIpfTemplatesTest.java`:

```powershell
java InlineIpfTemplatesTest.java
```

Keep the test file beside the script so Java 25 can locate the source automatically. The 25 tests need no external libraries. They cover all twelve allowed response codes (including `408` and `409`), template listing, emitting schema references without adding missing definitions, unsupported versions/forms, preservation of surrounding text, comments/newlines, repeated runs and file protection. They also cover repeated GET/POST methods across parameterized paths, quoted/unquoted path keys, and rejection of duplicate methods within the same path.

The optional `examples` directory contains a synthetic input and the generated result. It demonstrates the supported format and is not a production library export.
