package com.example.shoppingmall;

import com.example.shoppingmall.auth.*;
import java.time.Instant;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.mail.MailSendException;
import java.util.Optional;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("メール認証・会員登録")
class AuthenticationUnitTest {
    private final EmailVerificationRepository challenges = mock(EmailVerificationRepository.class);
    private final EmailSendLimitRepository limits = mock(EmailSendLimitRepository.class);
    private final MemberRepository repository = mock(MemberRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final VerificationMailer mailer = mock(VerificationMailer.class);
    private final EmailVerificationService verification = new EmailVerificationService(challenges, limits, repository, encoder, mailer);
    private final MemberService members = new MemberService(repository, encoder, verification);
    private static final String EMAIL = "buyer@example.test";

    private EmailVerificationEntity activeChallenge() {
        var challenge = new EmailVerificationEntity();
        challenge.setSessionHash("session");
        challenge.setWindowStartedAt(Instant.now());
        challenge.setExpiresAt(Instant.now().plusSeconds(180));
        challenge.setCodeHash("encoded");
        when(challenges.findLockedByEmail(EMAIL)).thenReturn(Optional.of(challenge));
        return challenge;
    }

    @Test
    @DisplayName("正常系｜認証メールを送信し、コードはハッシュで保持する")
    void sendStoresOnlyTheEncodedCode() throws Exception {
        // 前提
        var challenge = activeChallenge();
        when(encoder.encode(matches("[0-9]{6}"))).thenReturn("new-hash");

        // 操作
        var result = verification.send(" Buyer@EXAMPLE.TEST ", "session", "127.0.0.1");

        // 期待結果
        assertThat(result.retryAfterSeconds()).isEqualTo(60);
        assertThat(result.expiresInSeconds()).isBetween(295, 300);
        assertThat(challenge.getCodeHash()).isEqualTo("new-hash");
        assertThat(challenge.getSendCount()).isEqualTo(1);
        verify(mailer).send(eq(EMAIL), matches("[0-9]{6}"));
    }

    @Test
    @DisplayName("異常系｜再送待機中はメールを送信しない")
    void denyImmediateResend() throws Exception {
        // 前提
        var challenge = activeChallenge();
        challenge.setSentAt(Instant.now());

        // 操作
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> verification.send(EMAIL, "session", "127.0.0.1");

        // 期待結果
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(429));
        verify(mailer, never()).send(anyString(), anyString());
    }

    @Test
    @DisplayName("異常系｜メール送信失敗時にコードを無効化する")
    void invalidateCodeWhenMailFails() throws Exception {
        // 前提
        var challenge = activeChallenge();
        doThrow(new MailSendException("test failure")).when(mailer).send(eq(EMAIL), anyString());

        // 操作
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> verification.send(EMAIL, "session", "127.0.0.1");

        // 期待結果
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(503));
        assertThat(challenge.getCodeHash()).isNull();
    }

    @Test
    @DisplayName("正常系・異常系｜認証済みコードは一度だけ消費できる")
    void consumeVerifiedCodeOnlyOnce() throws Exception {
        // 前提
        var challenge = activeChallenge();
        when(encoder.matches("123456", "encoded")).thenReturn(true);

        // 操作
        var verified = verification.verify(EMAIL, "123456", "session");
        verification.consume(EMAIL, "session");
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> verification.consume(EMAIL, "session");

        // 期待結果
        assertThat(verified.validForSeconds()).isEqualTo(600);
        assertThat(challenge.getConsumedAt()).isNotNull();
        assertThat(challenge.getCodeHash()).isNull();
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    @DisplayName("異常系｜別セッションと期限切れコードを拒否する")
    void denyWrongSessionAndExpiredCode() throws Exception {
        // 前提
        var challenge = activeChallenge();

        // 操作
        var foreign = catchThrowable(() -> verification.verify(EMAIL, "123456", "another"));
        challenge.setExpiresAt(Instant.now().minusSeconds(1));
        var expired = catchThrowable(() -> verification.verify(EMAIL, "123456", "session"));

        // 期待結果
        assertThat(foreign).isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(expired).isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(challenge.getAttemptCount()).isZero();
        verifyNoInteractions(encoder);
    }

    @Test
    @DisplayName("境界値｜5回目の不一致後は入力を制限する")
    void lockOutAfterFailedGuesses() throws Exception {
        // 前提
        var challenge = activeChallenge();
        challenge.setAttemptCount(4);

        // 操作
        var fifth = catchThrowable(() -> verification.verify(EMAIL, "000000", "session"));
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> verification.verify(EMAIL, "000000", "session");

        // 期待結果
        assertThat(fifth).hasMessageContaining("残りの入力回数: 0");
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(429));
        assertThat(challenge.getAttemptCount()).isEqualTo(5);
        verify(encoder, times(1)).matches("000000", "encoded");
    }

    @Test
    @DisplayName("正常系｜認証済みメールで一般会員を作成し、平文パスワードを保存しない")
    void registerWithVerifiedAddress() throws Exception {
        // 前提
        activeChallenge().setVerifiedAt(Instant.now());
        when(encoder.encode("sample-password")).thenReturn("password-hash");
        when(repository.saveAndFlush(any(MemberEntity.class))).thenAnswer(invocation -> {
            MemberEntity entity = invocation.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(entity, "id", 1L);
            return entity;
        });

        // 操作
        var result = members.register(new MemberService.Registration(" Buyer@EXAMPLE.TEST ", "sample-password", " 山田 "), "session");

        // 期待結果
        assertThat(result.email()).isEqualTo(EMAIL);
        assertThat(result.role()).isEqualTo("MEMBER");
        assertThat(result.name()).isEqualTo("山田");
        assertThat(result.points()).isZero();
        verify(repository).saveAndFlush(argThat(member ->
            "password-hash".equals(member.getPasswordHash()) && member.getEmailVerifiedAt() != null));
    }

    @Test
    @DisplayName("異常系｜既存メールアドレスを重複登録しない")
    void denyDuplicateMember() throws Exception {
        // 前提
        when(repository.existsByEmail(EMAIL)).thenReturn(true);

        // 操作
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () ->
            members.create(new MemberService.Registration(EMAIL, "sample-password", "山田"), "MEMBER");

        // 期待結果
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(409));
        verify(repository, never()).saveAndFlush(any());
    }
}
