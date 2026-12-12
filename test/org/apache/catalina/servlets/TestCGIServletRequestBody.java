/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.servlets;

import java.io.File;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.compat.JrePlatform;

/*
 * The CGI Servlet must pass the request body (if any) to the CGI process and
 * then close the standard input of that process regardless of whether the
 * request declared a content length. If standard input is left open, a CGI
 * script that reads it never completes and the request processing thread and
 * the CGI process are held indefinitely.
 */
public class TestCGIServletRequestBody extends TomcatBaseTest {

    private static final String SCRIPT_NAME = "echo-stdin.sh";
    private static final String END_MARKER = "CGI-END";
    private static final String REQUEST_BODY = "Hello CGI\n";
    private static final int SO_TIMEOUT_MS = 10000;


    @Test
    public void testGetWithoutBody() throws Exception {
        String request =
                "GET /cgi-bin/" + SCRIPT_NAME + " HTTP/1.1" + CRLF +
                "Host: localhost" + CRLF +
                "Connection: close" + CRLF +
                CRLF;

        doTest(request, END_MARKER + "\n");
    }


    @Test
    public void testPostWithContentLength() throws Exception {
        String request =
                "POST /cgi-bin/" + SCRIPT_NAME + " HTTP/1.1" + CRLF +
                "Host: localhost" + CRLF +
                "Content-Type: text/plain" + CRLF +
                "Content-Length: " + REQUEST_BODY.length() + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                REQUEST_BODY;

        doTest(request, REQUEST_BODY + END_MARKER + "\n");
    }


    @Test
    public void testPostChunkedWithoutContentLength() throws Exception {
        String request =
                "POST /cgi-bin/" + SCRIPT_NAME + " HTTP/1.1" + CRLF +
                "Host: localhost" + CRLF +
                "Content-Type: text/plain" + CRLF +
                "Transfer-Encoding: chunked" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                Integer.toHexString(REQUEST_BODY.length()) + CRLF +
                REQUEST_BODY + CRLF +
                "0" + CRLF +
                CRLF;

        doTest(request, REQUEST_BODY + END_MARKER + "\n");
    }


    private void doTest(String request, String expectedBody) throws Exception {
        // The test CGI script is a POSIX shell script
        Assume.assumeFalse("Test requires a POSIX shell", JrePlatform.IS_WINDOWS);
        File shell = new File("/bin/sh");
        Assume.assumeTrue("Test requires /bin/sh", shell.canExecute());

        File docBase = Files.createTempDirectory(getTemporaryDirectory().toPath(), "cgi").toFile();
        addDeleteOnTearDown(docBase);
        File cgiDir = new File(docBase, "WEB-INF/cgi");
        Assert.assertTrue(cgiDir.mkdirs());

        // Echoes standard input (until EOF) and then a marker
        String script =
                "echo \"Content-Type: text/plain\"\n" +
                "echo \"\"\n" +
                "cat\n" +
                "echo \"" + END_MARKER + "\"\n";
        Files.write(new File(cgiDir, SCRIPT_NAME).toPath(), script.getBytes(StandardCharsets.US_ASCII));

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("", docBase.getAbsolutePath());
        ctx.setPrivileged(true);

        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        w.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        w.addInitParameter("executable", shell.getAbsolutePath());
        w.addInitParameter("passShellEnvironment", "true");
        ctx.addServletMappingDecoded("/cgi-bin/*", "cgi");

        tomcat.start();

        CgiClient client = new CgiClient(getPort());
        client.setRequest(new String[] { request });
        client.connect(SO_TIMEOUT_MS, SO_TIMEOUT_MS);
        try {
            client.processRequest(true);
        } catch (SocketTimeoutException ste) {
            Assert.fail("No response from the CGI Servlet within [" + SO_TIMEOUT_MS +
                    "] ms. The standard input of the CGI process was probably not closed.");
        } finally {
            client.disconnect();
        }

        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        String body = client.getResponseBody();
        Assert.assertNotNull(body);
        Assert.assertTrue("Unexpected response body [" + body + "]", body.contains(expectedBody));
    }


    private static class CgiClient extends SimpleHttpClient {

        CgiClient(int port) {
            setPort(port);
        }

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }
}
