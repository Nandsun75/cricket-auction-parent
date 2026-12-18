package com.cricketauction.auction.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.common.web.GlobalExceptionHandler;
import com.cricketauction.media.StoredBlob;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(AuctionImageController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class AuctionImageControllerTest {

    private static final String URL = "/api/v1/auctions/aB3dE5fG7hJ9/image";
    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    @Autowired
    MockMvc mvc;

    @MockitoBean
    AuctionImageService images;

    private static RequestPostProcessor auctioneer() {
        return jwt().jwt(j -> j.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }

    @Test
    void uploadReturnsImageUrl() throws Exception {
        when(images.upload(eq("aB3dE5fG7hJ9"), eq(42L), any()))
                .thenReturn(new AuctionImageResponse(URL + "?v=abc"));

        mvc.perform(multipart(HttpMethod.PUT, URL).file(new MockMultipartFile("file", "b.png", "image/png", PNG))
                        .with(auctioneer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imageUrl").value(URL + "?v=abc"));
    }

    @Test
    void uploadRequiresAuctioneerRoleAndToken() throws Exception {
        mvc.perform(multipart(HttpMethod.PUT, URL).file(new MockMultipartFile("file", "b.png", "image/png", PNG))
                        .with(jwt().jwt(j -> j.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_VIEWER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        mvc.perform(multipart(HttpMethod.PUT, URL).file(new MockMultipartFile("file", "b.png", "image/png", PNG)))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(images);
    }

    @Test
    void uploadMapsServiceErrorsToProblemDetails() throws Exception {
        when(images.upload(any(), eq(42L), any())).thenThrow(new ApiException(
                HttpStatus.FORBIDDEN, "NOT_AUCTION_OWNER", "Only the auction owner can perform this action."));

        mvc.perform(multipart(HttpMethod.PUT, URL).file(new MockMultipartFile("file", "b.png", "image/png", PNG))
                        .with(auctioneer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("NOT_AUCTION_OWNER"));
    }

    @Test
    void payloadAboveTheMultipartLimitIs413ImageTooLarge() throws Exception {
        when(images.upload(any(), eq(42L), any()))
                .thenThrow(new org.springframework.web.multipart.MaxUploadSizeExceededException(10_485_760L));

        mvc.perform(multipart(HttpMethod.PUT, URL).file(new MockMultipartFile("file", "b.png", "image/png", PNG))
                        .with(auctioneer()))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("IMAGE_TOO_LARGE"));
    }

    @Test
    void nonMultipartBodyIs415AndOtherMethodsAre405() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(URL)
                        .contentType("application/json").content("{}").with(auctioneer()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(URL)
                        .with(auctioneer()))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(URL)
                        .with(auctioneer()))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void downloadIsPublicAndCarriesContentTypeAndCacheHeaders() throws Exception {
        when(images.download("aB3dE5fG7hJ9")).thenReturn(new StoredBlob("image/png", PNG));

        mvc.perform(get(URL))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(content().bytes(PNG));
    }

    @Test
    void downloadWithoutImageIs404() throws Exception {
        when(images.download("aB3dE5fG7hJ9")).thenThrow(
                new ApiException(HttpStatus.NOT_FOUND, "IMAGE_NOT_FOUND", "This auction has no image."));

        mvc.perform(get(URL))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("IMAGE_NOT_FOUND"));
    }
}
