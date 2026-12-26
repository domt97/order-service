package com.dotran.oms.order.infrastructure.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("JsonBodyFilter: JSON only, at most 16 KB")
class JsonBodyFilterTest {

    private static final String PATH = "/v1/order/me/delivery-quotes";

    private final JsonBodyFilter filter = new JsonBodyFilter();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    /** As Tomcat gives it: a chunked body has no length (nor has one sent over HTTP/2 without it). */
    private static MockHttpServletRequest request(byte[] body, boolean chunked) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", PATH) {
            @Override
            public long getContentLengthLong() {
                return chunked ? -1 : super.getContentLengthLong();
            }

            @Override
            public int getContentLength() {
                return chunked ? -1 : super.getContentLength();
            }
        };
        request.setContentType("application/json");
        request.setContent(body);
        return request;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("16,384 bytes pass unchanged; one more → 413 and nothing behind the filter runs")
    void size(boolean chunked) throws Exception {
        byte[] max = "x".repeat(JsonBodyFilter.MAX_BODY).getBytes(StandardCharsets.US_ASCII);
        filter.doFilter(request(max, chunked), response, chain);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(chain.getRequest().getInputStream().readAllBytes()).isEqualTo(max);

        MockFilterChain never = new MockFilterChain();
        filter.doFilter(request(new byte[JsonBodyFilter.MAX_BODY + 1], chunked), response, never);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"status\":413", "\"code\":\"PAYLOAD_TOO_LARGE\"",
                "\"path\":\"" + PATH + "\"");
        assertThat(never.getRequest()).isNull();
    }

    @Test
    @DisplayName("the largest valid request, every character a pair of JSON escapes, is below the limit")
    void largestValid() {
        String emoji = "\\ud83d\\ude00";
        String address = "{\"line1\":\"" + emoji.repeat(255) + "\",\"line2\":\"" + emoji.repeat(255) + "\",\"ward\":\""
                + emoji.repeat(100) + "\",\"district\":\"" + emoji.repeat(100) + "\",\"city\":\"" + emoji.repeat(100)
                + "\",\"postalCode\":\"" + emoji.repeat(20) + "\",\"country\":\"VN\"}";
        String id = "00000000-0000-0000-0000-000000000000";
        String stores = IntStream.range(0, 10).mapToObj(i -> "{\"merchantId\":\"" + id + "\",\"storeId\":\"" + id + "\"}")
                .collect(Collectors.joining(","));
        assertThat("{\"address\":" + address + ",\"stores\":[" + stores + "]}").hasSizeLessThan(JsonBodyFilter.MAX_BODY);
    }

    @Test
    @DisplayName("no body and no content type (accept) passes; a form is refused before its size is looked at")
    void otherBodies() throws Exception {
        filter.doFilter(new MockHttpServletRequest("POST", PATH), response, chain);
        assertThat(chain.getRequest()).isNotNull();

        MockHttpServletRequest form = request(new byte[JsonBodyFilter.MAX_BODY + 1], false);
        form.setContentType("application/x-www-form-urlencoded");
        MockFilterChain never = new MockFilterChain();
        filter.doFilter(form, response, never);
        assertThat(response.getStatus()).isEqualTo(415);
        assertThat(never.getRequest()).isNull();
    }
}
