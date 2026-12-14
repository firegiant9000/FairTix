package com.fairtix.branding.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class EmbedScriptControllerTest {

  private static String body(String baseUrl) {
    ResponseEntity<String> res = new EmbedScriptController(baseUrl).embedScript();
    return res.getBody();
  }

  @Test
  void trailingSlashIsStrippedFromBaseUrl() {
    assertThat(body("https://tickets.example.com/"))
        .contains("var base = \"https://tickets.example.com\";");
  }

  @Test
  void baseUrlWithoutTrailingSlashIsUnchanged() {
    assertThat(body("https://tickets.example.com"))
        .contains("var base = \"https://tickets.example.com\";");
  }

  @Test
  void doubleQuoteIsEscaped() {
    assertThat(body("https://a.test/x\"y")).contains("var base = \"https://a.test/x\\\"y\";");
  }

  @Test
  void backslashIsEscaped() {
    assertThat(body("https://a.test/x\\y")).contains("var base = \"https://a.test/x\\\\y\";");
  }

  @Test
  void newlineIsEscaped() {
    String js = body("https://a.test/x\ny");
    assertThat(js).contains("var base = \"https://a.test/x\\ny\";");
    assertThat(js).doesNotContain("x\ny");
  }

  @Test
  void lessThanIsEscapedSoScriptCloseTagNeverAppearsRaw() {
    String js = body("https://a.test/</script><script>alert(1)");
    assertThat(js).contains("var base = \"https://a.test/\\u003C/script>\\u003Cscript>alert(1)\";");
    assertThat(js).doesNotContain("</script>");
    assertThat(js).doesNotContain("<");
  }

  @Test
  void responseHasOkStatusJavascriptContentTypeAndCacheControl() {
    ResponseEntity<String> res = new EmbedScriptController("https://tickets.example.com").embedScript();
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(res.getHeaders().getContentType()).isNotNull();
    assertThat(res.getHeaders().getContentType().toString()).isEqualTo("application/javascript");
    assertThat(res.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("public, max-age=300");
  }

  @Test
  void bodyContainsEmbedIframePathAndResizeSourceCheck() {
    String js = body("https://tickets.example.com");
    assertThat(js).contains("iframe.src = base + '/embed/' + encodeURIComponent(org);");
    assertThat(js).contains("if (ev.source !== iframe.contentWindow) return;");
    assertThat(js).contains("ev.data.type === 'fairtix:resize'");
  }
}
