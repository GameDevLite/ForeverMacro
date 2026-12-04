import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Dependency-free tests. Run with Java 25 beside InlineIpfTemplates.java. */
public class InlineIpfTemplatesTest {
    static int passed;
    static final String BASE="exchange_modules/example/ipf-api-common-oas/2.2.0/";
    @FunctionalInterface interface Check { void run() throws Exception; }
    static void test(String name,Check action)throws Exception{action.run();passed++;System.out.println("PASS: "+name);}
    static void ok(boolean v){if(!v)throw new AssertionError("Condition was false");}
    static void eq(Object a,Object b){if(!Objects.equals(a,b))throw new AssertionError("Expected "+b+", got "+a);}
    static void fails(Check action,String part)throws Exception{try{action.run();}catch(Exception e){if(Objects.toString(e.getMessage(),"").contains(part))return;throw e;}throw new AssertionError("Expected "+part);}
    static String api(String body){return "openapi: 3.0.1\ninfo: {title: Example, version: v1}\npaths:\n  /example:\n    get:\n"+body;}
    static String param(String n){return "        - $ref: "+BASE+"ipf-headers.yaml#/components/parameters/"+n+"\n";}
    static String response(String c){return "        '"+c+"':\n          $ref: "+BASE+"ipf-response.yaml#/components/responses/"+c+"\n";}
    static String run(String text){return InlineIpfTemplates.transform(text).text();}
    static int count(String text,String value){return(text.length()-text.replace(value,"").length())/value.length();}
    public static void main(String[] args)throws Exception{
        test("five parameters become local refs and shared definitions",()->{
            String body="      parameters:\n";for(String n:InlineIpfTemplates.PARAMS)body+=param(n);
            String out=run(api(body));ok(out.contains("- $ref: '#/components/parameters/clientId'"));ok(out.contains("name: client_id"));eq(count(out,"    clientId:\n"),1);ok(!out.contains("exchange_modules"));ok(!out.contains("ipfBaseError"));
        });
        test("response closure includes shared headers and base schema",()->{
            String out=run(api("      responses:\n"+response("400")));ok(out.contains("$ref: '#/components/responses/ipfBadRequest'"));ok(out.contains("    ipfBaseError:\n"));eq(count(out,"\n    AF-ResponseTime:\n"),1);ok(out.contains("$ref: '#/components/headers/AF-ResponseTime'"));ok(out.contains("type: integer"));ok(!out.contains("ipfSimpleError"));
        });
        test("401 uses its own schema without common headers",()->{
            String out=run(api("      responses:\n"+response("401")));ok(out.contains("ipfUnauthorized"));ok(out.contains("    ipfSimpleError:\n"));ok(!out.contains("AF-TrackingId"));ok(!out.contains("ipfBaseError"));
        });
        test("all twelve statuses include 408 and 409",()->{
            String body="      responses:\n";for(String c:InlineIpfTemplates.RESPONSES)body+=response(c);String out=run(api(body));ok(out.contains("    ipfRequestTimeout:\n"));ok(out.contains("    ipfConflict:\n"));eq(count(out,"    ipfBaseError:\n"),1);eq(count(out,"    ipfSimpleError:\n"),1);
        });
        test("multiple methods and parameterized paths reuse components",()->{
            String text="openapi: 3.0.3\npaths:\n";for(String p:List.of("/cases/{id}","'/users/{id}'","\"/other/{id}\"")){text+="  "+p+":\n";for(String m:InlineIpfTemplates.METHODS)text+="    "+m+":\n      parameters:\n"+param("clientId");}
            String out=run(text);eq(count(out,"$ref: '#/components/parameters/clientId'"),24);eq(count(out,"    clientId:\n"),1);
        });
        test("second run is byte-identical with zero changes",()->{
            String out=run(api("      responses:\n"+response("400")+response("401")));var again=InlineIpfTemplates.transform(out);eq(again.text(),out);eq(again.changes().size(),0);
        });
        test("matching definitions are reused with a new external reference",()->{
            String first=run(api("      parameters:\n"+param("clientId")));String out=run(first.replace("      parameters:\n","      parameters:\n"+param("clientId")));eq(count(out,"    clientId:\n"),1);
        });
        test("parameter name conflicts fail without overwrite",()->{
            String first=run(api("      parameters:\n"+param("clientId")));String next=first.replace("      parameters:\n","      parameters:\n"+param("clientId")).replace("name: client_id","name: different");fails(()->run(next),"Component conflict");
        });
        test("schema conflicts fail",()->{
            fails(()->run(api("      responses:\n"+response("400"))+"components:\n  schemas:\n    ipfBaseError:\n      type: string\n"),"components.schemas.ipfBaseError");
        });
        test("unrelated components and trailing root metadata survive",()->{
            String out=run(api("      responses:\n"+response("400"))+"components:\n  securitySchemes:\n    Existing:\n      type: apiKey\n      in: header\n      name: x-key\n  schemas:\n    Custom:\n      type: string\nx-extra: unchanged\n");ok(out.contains("  securitySchemes:\n    Existing:\n      type: apiKey\n      in: header\n      name: x-key\n"));ok(out.contains("    Custom:\n      type: string\n"));ok(out.endsWith("x-extra: unchanged\n"));
        });
        test("empty components and sections become block mappings",()->{
            for(String suffix:List.of("components: {} # root\n","components:\n  schemas: {} # schemas\n  headers: {}\n  responses: {}\n")){String out=run(api("      responses:\n"+response("400"))+suffix);ok(out.contains("    ipfBaseError:\n"));eq(run(out),out);}
        });
        test("existing local error schema refs gain missing definitions",()->{
            String out=run(api("      responses:\n        '400':\n          description: Error\n          content:\n            application/json:\n              schema:\n                $ref: '#/components/schemas/ipfBaseError'\n"));ok(out.contains("    ipfBaseError:\n"));eq(run(out),out);
        });
        test("direct header refs become local without adding schemas",()->{
            String out=run(api("      responses:\n        '200':\n          description: OK\n          headers:\n            AF-TrackingId:\n              $ref: "+BASE+"ipf-response-headers.yaml#/components/headers/AF-TrackingId\n"));ok(out.contains("$ref: '#/components/headers/AF-TrackingId'"));ok(!out.contains("schemas:"));
        });
        test("unknown refs and block scalar data stay unchanged",()->{
            String text=api("      parameters:\n"+param("Other")+"      description: |\n        parameters:\n          - $ref: "+BASE+"ipf-headers.yaml#/components/parameters/clientId\n");eq(run(text),text);
        });
        test("comments and adjacent operation metadata are retained",()->{
            String out=run(api("      parameters:\n"+param("clientId").stripTrailing()+" # keep\n      operationId: test\n"));ok(out.contains("# keep"));ok(out.contains("      operationId: test\n"));
        });
        test("CRLF and final newline conventions survive",()->{
            String text=api("      responses:\n"+response("400")).replace("\n","\r\n");String out=run(text);ok(out.endsWith("\r\n"));ok(!java.util.regex.Pattern.compile("(?<!\\r)\\n").matcher(out).find());ok(!run(text.stripTrailing()).endsWith("\n"));
        });
        test("document end marker stays last",()->{String out=run(api("      responses:\n"+response("400"))+"...\n");ok(out.endsWith("...\n"));ok(out.indexOf("components:")<out.indexOf("...\n"));});
        test("custom components indentation survives",()->{
            String out=run(api("      responses:\n"+response("400"))+"components:\n    schemas:\n        Custom:\n            type: string\n");ok(out.contains("        ipfBaseError:\n"));eq(run(out),out);
        });
        test("duplicate methods and unsupported reference forms fail",()->{
            fails(()->run("openapi: 3.0.3\npaths:\n  /x/{id}:\n    get:\n      responses: {}\n    get:\n      responses: {}\n"),"Duplicate block mapping key 'get'");fails(()->run(api("      parameters:\n        - {$ref: '"+BASE+"ipf-headers.yaml#/components/parameters/clientId'}\n")),"standalone block-style");fails(()->run(api("      parameters:\n"+param("clientId")+"          description: override\n")),"only field");fails(()->run(api("      parameters:\n"+param("clientId")).replace("/2.2.0/","/3.0.0/")),"Unsupported library version");
        });
        test("schema refs inside example and extension data stay literal",()->{
            String text=api("      responses:\n        '200':\n          description: OK\n          content:\n            application/json:\n              example:\n                schema:\n                  $ref: '#/components/schemas/ipfBaseError'\n")+"x-data:\n  schema:\n    $ref: '#/components/schemas/ipfSimpleError'\n";eq(run(text),text);
        });
        test("opaque components mappings fail before modification",()->{
            fails(()->run(api("      parameters:\n"+param("clientId"))+"components: {parameters: {}}\n"),"components must be a block mapping");
        });
        test("matching schemas are reused and comments are preserved",()->{
            String first=run(api("      responses:\n"+response("400")));
            String next=first.replace("    ipfBaseError:\n","    ipfBaseError:\n      # keep schema comment\n").replace("$ref: '#/components/responses/ipfBadRequest'","$ref: "+BASE+"ipf-response.yaml#/components/responses/400");
            String out=run(next);eq(count(out,"    ipfBaseError:\n"),1);ok(out.contains("# keep schema comment"));
        });
        test("CLI dry-run, exclusive writes and no output on conflicts",()->{
            Path dir=Files.createTempDirectory("ipf-components-test-").toAbsolutePath().normalize();try{
                Path input=dir.resolve("api.yaml"),output=dir.resolve("out.yaml");String text=api("      responses:\n"+response("400"));Files.writeString(input,text);
                InlineIpfTemplates.run(new String[]{"--input",input.toString(),"--dry-run"});ok(!Files.exists(output));InlineIpfTemplates.run(new String[]{"--input",input.toString(),"--output",output.toString()});ok(Files.readString(output).contains("ipfBadRequest"));eq(Files.readString(input),text);fails(()->InlineIpfTemplates.run(new String[]{"--input",input.toString(),"--output",output.toString()}),"already exists");
                Files.writeString(input,text+"components:\n  schemas:\n    ipfBaseError:\n      type: string\n");Path failed=dir.resolve("failed.yaml");fails(()->InlineIpfTemplates.run(new String[]{"--input",input.toString(),"--output",failed.toString()}),"Component conflict");ok(!Files.exists(failed));
            }finally{Path temp=Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();if(!dir.startsWith(temp)||!dir.getFileName().toString().startsWith("ipf-components-test-"))throw new IOException("Unexpected cleanup path");try(var paths=Files.walk(dir)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}}
        });
        System.out.println("All "+passed+" tests passed.");
    }
}
