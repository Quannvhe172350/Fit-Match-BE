package com.fitmatch.service;

import com.fitmatch.common.enums.*;
import com.fitmatch.dto.auth.*;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.*;
import com.fitmatch.security.*;
import com.fitmatch.service.impl.AuthServiceImpl;
import com.fitmatch.service.support.EmailVerificationIssuer;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SecurityRegressionTest {
    @Mock UserRepository users;
    @Mock VerificationTokenRepository verification;
    @Mock PasswordEncoder passwords;
    @Mock JwtTokenProvider tokens;
    @Mock EmailService email;
    @Mock EmailVerificationIssuer issuer;
    @Mock GoogleTokenVerifier google;
    @Mock RefreshTokenStore refresh;
    @InjectMocks AuthServiceImpl service;
    User user(String googleId,boolean verified) {
        return User.builder().id(1L).username("audit").email("stored@example.test").googleId(googleId)
                .role(Role.ROLE_CUSTOMER).status(UserStatus.ACTIVE).emailVerified(verified).build();
    }
    void google(User user,String sub,String email) {
        var payload=new GoogleIdToken.Payload();payload.setSubject(sub);payload.setEmail(email);payload.setEmailVerified(true);
        when(google.verify("provider-token")).thenReturn(payload);
        if (sub.equals(user.getGoogleId())) when(users.findByGoogleId(sub)).thenReturn(Optional.of(user));
        else {
            when(users.findByGoogleId(sub)).thenReturn(Optional.empty());
            when(users.findByEmail(email)).thenReturn(Optional.of(user));
        }
    }
    @Test void preRegisteredUnverifiedPasswordCannotGainGoogleVerifiedIdentity() {
        var user=user(null,false);google(user,"new-sub",user.getEmail());
        assertThatThrownBy(()->service.googleLogin(new GoogleLoginRequest("provider-token"))).isInstanceOf(BusinessException.class);
        assertThat(user.isEmailVerified()).isFalse();assertThat(user.getGoogleId()).isNull();verifyNoInteractions(tokens);
    }
    @Test void differentGoogleSubjectCannotEnterExistingAccount() {
        var user=user("original-sub",true);google(user,"different-sub",user.getEmail());
        assertThatThrownBy(()->service.googleLogin(new GoogleLoginRequest("provider-token"))).isInstanceOf(BusinessException.class);
        verifyNoInteractions(tokens);
    }
    @Test void googleCannotVerifyAnUnrelatedStoredEmail() {
        var user=user("known-sub",false);google(user,"known-sub","actual@example.test");
        assertThatThrownBy(()->service.googleLogin(new GoogleLoginRequest("provider-token"))).isInstanceOf(BusinessException.class);
        assertThat(user.isEmailVerified()).isFalse();verifyNoInteractions(tokens);
    }
    @Test void refreshReplayRevokesExistingTokens() {
        var user=user(null,true);
        when(tokens.getUsernameFromRefreshToken("used")).thenReturn("audit");
        when(users.findByUsername("audit")).thenReturn(Optional.of(user));
        when(refresh.consume("used",1L,0)).thenReturn(RefreshTokenStore.Consumption.REPLAY);
        assertThatThrownBy(()->service.refreshToken(new RefreshTokenRequest("used"))).isInstanceOf(BusinessException.class);
        assertThat(user.getTokenVersion()).isEqualTo(1);
    }
    @Test void passwordLimitUsesUtf8Bytes() {
        var validator=new com.fitmatch.common.validation.StrongPasswordValidator();
        assertThat(validator.isValid("A".repeat(70)+"1!",null)).isTrue();
        assertThat(validator.isValid("A".repeat(71)+"1!",null)).isFalse();
        assertThat(validator.isValid("ắ".repeat(24)+"1!",null)).isFalse();
    }
    @Test void malformedGoogleTokenIsAControlledAuthenticationFailure() {
        var properties=new com.fitmatch.config.GoogleOAuthProperties();properties.setClientIds(List.of("audit-client"));
        assertThatThrownBy(()->new GoogleTokenVerifier(properties).verify("invalid"))
                .isInstanceOf(BusinessException.class);
    }
}
