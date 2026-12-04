# IPF local component templates

A single Java 25 source file that replaces selected external IPF references with internal OpenAPI component references and adds the required reusable definitions once.

## Run

Only a full JDK 25 installation, `InlineIpfTemplates.java` and your input YAML are needed. No external libraries, application JAR, Maven, Node.js or network access are required. The script does not read the referenced `exchange_modules` files.

```powershell
java InlineIpfTemplates.java --input api.yaml --dry-run
java InlineIpfTemplates.java --input api.yaml --output api-local.yaml
java InlineIpfTemplates.java --templates
```

Run from the script's directory or specify its absolute path. Input/output paths may be absolute. Keep output beside input to preserve unrelated relative references. Existing files are never overwritten. All transformations and conflict checks finish before output is written. Exit code 0 means success (including no changes); 1 means failure.

## Result

Operation references become short local references:

```yaml
parameters:
  - $ref: '#/components/parameters/clientId'
responses:
  '400':
    $ref: '#/components/responses/ipfBadRequest'
```

Only required definitions are added:

- `components.parameters`: incoming header parameters;
- `components.headers`: reusable response headers;
- `components.responses`: reusable error responses;
- `components.schemas`: `ipfBaseError` and/or `ipfSimpleError`.

Common error responses reference the four shared headers and `ipfBaseError`. The 401 response is `ipfUnauthorized`, uses `ipfSimpleError`, and does not receive common headers. Other response names are `ipfBadRequest`, `ipfNotFound`, `ipfMethodNotAllowed`, `ipfNotAcceptable`, `ipfRequestTimeout`, `ipfConflict`, `ipfUnsupportedMediaType`, `ipfTooManyRequests`, `ipfInternalServerError`, `ipfBadGateway`, and `ipfGatewayTimeout`.

`ipfSimpleError` requires `description` and `error`. `ipfBaseError` requires `message`, and defines `error_id`, `message` and a nested `cause` with `system`, `code`, `message` and `error`. Inspect all complete definitions with `--templates`.

The script creates missing `components`/subsections and accepts empty `{}` placeholders. When creating a new components block it places `schemas` first. New definitions in an existing subsection are inserted before its existing definitions. Existing unrelated content is retained.

Existing local references to either error schema under API response schema positions also cause the missing schema to be added. Arbitrary example and extension data is excluded. Already-inline parameters and responses are not automatically deduplicated; only selected external references are localized. Existing operation IDs, server settings, custom definitions and other references stay unchanged.

## Selection policy

OpenAPI 3.0.x and the `ipf-api-common-oas/2.2.0` profile are supported. Reference paths must start with `exchange_modules/`; IDs before the library segment may vary. File, section, identifier and use site must all match:

| Use site under paths | Source file/section | Allowed identifiers |
| --- | --- | --- |
| Path/operation parameters | ipf-headers.yaml / components/parameters | clientId, clientSecret, AF-TrackingId, AF-SystemId, AF-EndUserId |
| Named response headers | ipf-response-headers.yaml / components/headers | AF-TrackingId, AF-SystemId, AF-EndUserId, AF-ResponseTime |
| Operation responses | ipf-response.yaml / components/responses | 400, 401, 404, 405, 406, 408, 409, 415, 429, 500, 502, 504 |

Header/status keys must match the referenced identifier. All eight HTTP methods and parameterized paths such as `/cases/{id}` are supported. No absent operation parameters or response status codes are added. Internal references outside this selected scope are not rewritten.

## Existing definitions and conflicts

Matching existing definitions are reused. Equality is deliberately conservative: common indentation, blank lines and standalone comments are ignored, but field order, scalar spelling/quoting, sequence indentation and inline comments must otherwise match the embedded block. The script does not claim semantic equivalence for differently formatted YAML.

If the same target name exists with different content or equality cannot be established, the command fails with `Component conflict` and writes no output. It never silently overwrites a component. Reconcile the existing definition and the embedded template before retrying. Do not remove a custom schema without checking its existing callers.

A second run over generated output produces zero changes and returns identical text. Repeated external references across operations share one definition.

## Supported YAML subset

This remains a constrained text transformer, not a general YAML parser or OpenAPI validator. Relevant structures and components must be block mappings. Parameter references must share a line with their sequence dash; a selected `$ref` must be the only field in its object. Quoted/unquoted ordinary keys, inline comments, indentless parameter sequences and block-scalar descriptions are supported.

Detected selected flow-style references, sibling fields, mismatched identities, unknown library versions, duplicate block keys, tabs in indentation, directives and multiple documents fail. Anchored structures under paths fail. Flow-style components mappings other than `{}` fail when components must be added/checked. Escaped double-quoted structural keys are unsupported. Unsupported exotic layouts may remain unprocessed: check the change report against expected references.

Original text outside replaced reference lines and component insertions is retained. LF/CRLF style, final newline conventions and use-site comments are preserved. No external references to the selected standard definitions remain, but unrelated external references still need their target files.

Validate generated YAML and test internal parameter/header/response references with your migration/code-generation toolchain. This script does not verify that consumer compatibility. The embedded schema descriptions/examples are maintained templates; review them with the rest of the profile.

## Tests and maintenance

```powershell
java InlineIpfTemplatesTest.java
```

Keep the test file beside the script. Tests cover component closure, all allowed statuses, multiple paths/methods, reuse/conflicts, missing/empty sections, existing local schema refs, protected example data, comments/newlines, repeated runs and CLI file protection. Examples include an input and generated output.

Edit `parameter()`, `header()`, `response()` and `schema()` to maintain templates. Add a common error's code to `RESPONSES` and its title to `TITLES`; the latter uses `Map.ofEntries` to support more than ten entries. Distinct response structures need a separate case in `response()`. Keep the library profile version aligned with its templates.
