package vn.edu.epu.quanlyhoso.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.lang.reflect.Field;
import java.security.Key;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import vn.edu.epu.quanlyhoso.auth.dto.request.RegisterRequest;
import vn.edu.epu.quanlyhoso.auth.dto.response.AuthResponse;
import vn.edu.epu.quanlyhoso.auth.entity.Account;
import vn.edu.epu.quanlyhoso.auth.entity.Role;
import vn.edu.epu.quanlyhoso.auth.repository.AccountRepository;
import vn.edu.epu.quanlyhoso.auth.repository.RoleRepository;
import vn.edu.epu.quanlyhoso.auth.service.AuthService;
import vn.edu.epu.quanlyhoso.auth.service.JwtService;
import vn.edu.epu.quanlyhoso.common.exception.BusinessException;
import vn.edu.epu.quanlyhoso.common.security.ApplicationConfig;

/**
 * Kiểm thử đơn vị cho bảo mật xác thực: BCrypt, JWT, Bean Validation và AuthService.register.
 */
public class AuthAndSecurityUnitTest {

    private static final String TEST_SECRET_KEY =
            "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";
    private static final String OTHER_SECRET_KEY =
            "6A586E3272357538782F413F4428472B4B6250645367566B5970404E63526655";

    // ===================== BCrypt =====================

    @Test
    public void shouldHashPasswordWithBCryptAndVerifyCorrectly() {
        PasswordEncoder encoder = new ApplicationConfig(null).passwordEncoder();
        String rawPassword = "StrongPassword@2026";

        String hash1 = encoder.encode(rawPassword);
        String hash2 = encoder.encode(rawPassword);

        assertNotEquals(rawPassword, hash1, "Mật khẩu không được lưu dạng plain-text");
        assertFalse(hash1.contains(rawPassword), "Chuỗi hash không được chứa mật khẩu gốc");
        assertNotEquals(hash1, hash2, "Mỗi lần băm phải dùng salt ngẫu nhiên khác nhau");
        assertTrue(encoder.matches(rawPassword, hash1), "Mật khẩu đúng phải xác minh thành công");
        assertFalse(encoder.matches("WrongPassword", hash1), "Mật khẩu sai phải bị từ chối");
        assertFalse(encoder.matches("", hash1), "Mật khẩu rỗng phải bị từ chối");
    }

    @Test
    public void shouldUseBCryptCostAccordingToSecurityPolicy() {
        String hash = new ApplicationConfig(null).passwordEncoder().encode("MatKhau@123");

        // Không phụ thuộc phiên bản thuật toán ($2a/$2b/$2y), chỉ kiểm tra cấu trúc và cost theo chính sách.
        assertTrue(hash.matches("^\\$2[aby]?\\$\\d{2}\\$[./A-Za-z0-9]{53}$"), "Sai định dạng chuỗi BCrypt");
        int cost = Integer.parseInt(hash.split("\\$")[2]);
        assertEquals(ApplicationConfig.BCRYPT_STRENGTH, cost, "Cost phải đúng với cấu hình chính sách");
        assertTrue(cost >= ApplicationConfig.MIN_BCRYPT_STRENGTH, "Cost không được thấp hơn mức tối thiểu");
    }

    @Test
    public void shouldStillVerifyHashesCreatedWithDifferentCost() {
        // Đổi cost trong chính sách không được làm hỏng đăng nhập của mật khẩu đã lưu trước đó.
        String legacyHash = new BCryptPasswordEncoder(4).encode("MatKhau@123");
        assertTrue(new ApplicationConfig(null).passwordEncoder().matches("MatKhau@123", legacyHash));
    }

    // ===================== JWT =====================

    @Test
    public void shouldGenerateAndValidateJwtToken() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("admin_system", "ADMIN", true);

        String token = jwtService.generateToken(Map.of("role", "ADMIN"), account);

        assertEquals("admin_system", jwtService.extractUsername(token));
        assertEquals("ADMIN", jwtService.extractClaim(token, claims -> claims.get("role", String.class)));
        assertTrue(jwtService.isTokenValid(token, account));
    }

    @Test
    public void shouldRejectTokenWithTamperedSignature() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("admin_system", "ADMIN", true);
        String token = jwtService.generateToken(account);

        String tamperedToken = token.substring(0, token.length() - 4) + "AAAA";

        assertThrows(SignatureException.class, () -> jwtService.extractUsername(tamperedToken));
        assertFalse(jwtService.isTokenValid(tamperedToken, account));
    }

    @Test
    public void shouldRejectTokenSignedWithAnotherKey() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("admin_system", "ADMIN", true);
        String foreignToken = Jwts.builder()
                .setSubject("admin_system")
                .setExpiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key(OTHER_SECRET_KEY), SignatureAlgorithm.HS256)
                .compact();

        assertThrows(SignatureException.class, () -> jwtService.extractUsername(foreignToken));
        assertFalse(jwtService.isTokenValid(foreignToken, account));
    }

    @Test
    public void shouldRejectExpiredToken() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("giangvien01", "LECTURER", true);
        String expiredToken = Jwts.builder()
                .setSubject("giangvien01")
                .setIssuedAt(new Date(System.currentTimeMillis() - 2 * 60 * 60 * 1000))
                .setExpiration(new Date(System.currentTimeMillis() - 60 * 60 * 1000))
                .signWith(key(TEST_SECRET_KEY), SignatureAlgorithm.HS256)
                .compact();

        assertThrows(ExpiredJwtException.class, () -> jwtService.extractUsername(expiredToken));
        assertFalse(jwtService.isTokenValid(expiredToken, account), "Token hết hạn phải bị từ chối");
    }

    @Test
    public void shouldRejectTokenMissingRequiredSubjectClaim() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("giangvien01", "LECTURER", true);
        String noSubjectToken = Jwts.builder()
                .claim("role", "LECTURER")
                .setExpiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key(TEST_SECRET_KEY), SignatureAlgorithm.HS256)
                .compact();

        assertFalse(jwtService.isTokenValid(noSubjectToken, account), "Thiếu claim sub phải bị từ chối");
    }

    @Test
    public void shouldRejectMalformedToken() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("giangvien01", "LECTURER", true);

        assertThrows(MalformedJwtException.class, () -> jwtService.extractUsername("abc.def"));
        assertFalse(jwtService.isTokenValid("abc.def", account));
        assertFalse(jwtService.isTokenValid("", account));
    }

    @Test
    public void shouldRejectTokenIssuedForAnotherUser() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        String tokenOfA = jwtService.generateToken(account("user_a", "LECTURER", true));

        assertFalse(jwtService.isTokenValid(tokenOfA, account("user_b", "LECTURER", true)));
    }

    @Test
    public void shouldRejectValidTokenOfDisabledAccount() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account account = account("giangvien01", "LECTURER", true);
        String token = jwtService.generateToken(account);

        account.setIsActive(false); // admin vô hiệu hóa tài khoản sau khi token đã được cấp

        assertFalse(jwtService.isTokenValid(token, account), "Tài khoản bị vô hiệu hóa không được dùng token cũ");
    }

    // Lưu ý: hệ thống hiện không phát hành claim issuer (iss) / audience (aud) nên không có kiểm thử cho hai claim này.

    // ===================== Bean Validation =====================

    @Test
    public void shouldRejectInvalidRegisterRequestViaBeanValidation() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            RegisterRequest invalid = new RegisterRequest("ab", "123", "khong-phai-email");
            Set<ConstraintViolation<RegisterRequest>> violations = validator.validate(invalid);
            assertEquals(3, violations.size(), "Phải phát hiện đủ 3 lỗi: username ngắn, password ngắn, email sai");

            RegisterRequest valid = new RegisterRequest("gv_epu2026", "MatKhau@123", "gv@epu.edu.vn");
            assertTrue(validator.validate(valid).isEmpty(), "Dữ liệu hợp lệ phải không có lỗi validation");
        }
    }

    // ===================== AuthService.register =====================

    @Test
    public void shouldRegisterNewAccountWithHashedPasswordAndLecturerRole() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
        AccountRepository accountRepo = mock(AccountRepository.class);
        AtomicReference<Account> saved = new AtomicReference<>();
        when(accountRepo.findByUsername(anyString())).thenReturn(Optional.empty());
        when(accountRepo.findByEmail(anyString())).thenReturn(Optional.empty());
        when(accountRepo.saveAndFlush(any(Account.class))).thenAnswer(inv -> {
            saved.set(inv.getArgument(0));
            return inv.getArgument(0);
        });

        AuthService authService = authService(accountRepo, lecturerRoleRepo(), jwtService, passwordEncoder);
        AuthResponse response = authService.register(
                new RegisterRequest("giangvien01", "MatKhau@123", "gv01@epu.edu.vn"));

        assertEquals("LECTURER", response.getRole());
        assertEquals("giangvien01", jwtService.extractUsername(response.getToken()));
        assertTrue(passwordEncoder.matches("MatKhau@123", saved.get().getPassword()));
        assertTrue(saved.get().isEnabled());
    }

    @Test
    public void shouldRejectDuplicateUsernameOnRegister() throws Exception {
        AccountRepository accountRepo = mock(AccountRepository.class);
        when(accountRepo.findByUsername("admin_system")).thenReturn(Optional.of(new Account()));

        AuthService authService = authService(accountRepo, lecturerRoleRepo(), createConfiguredJwtService(),
                new BCryptPasswordEncoder());

        assertThrows(BusinessException.class, () -> authService.register(
                new RegisterRequest("admin_system", "MatKhau@123", "dup@epu.edu.vn")));
        verify(accountRepo, never()).saveAndFlush(any());
    }

    @Test
    public void shouldRejectDuplicateEmailOnRegister() throws Exception {
        AccountRepository accountRepo = mock(AccountRepository.class);
        when(accountRepo.findByUsername(anyString())).thenReturn(Optional.empty());
        when(accountRepo.findByEmail("gv@epu.edu.vn")).thenReturn(Optional.of(new Account()));

        AuthService authService = authService(accountRepo, lecturerRoleRepo(), createConfiguredJwtService(),
                new BCryptPasswordEncoder());

        BusinessException exception = assertThrows(BusinessException.class, () -> authService.register(
                new RegisterRequest("giangvien_moi", "MatKhau@123", "gv@epu.edu.vn")));
        assertTrue(exception.getMessage().contains("Email"));
        verify(accountRepo, never()).saveAndFlush(any());
    }

    @Test
    public void shouldFailWhenLecturerRoleDoesNotExist() throws Exception {
        AccountRepository accountRepo = mock(AccountRepository.class);
        when(accountRepo.findByUsername(anyString())).thenReturn(Optional.empty());
        when(accountRepo.findByEmail(anyString())).thenReturn(Optional.empty());
        RoleRepository emptyRoleRepo = mock(RoleRepository.class);
        when(emptyRoleRepo.findByRoleName("LECTURER")).thenReturn(Optional.empty());

        AuthService authService = authService(accountRepo, emptyRoleRepo, createConfiguredJwtService(),
                new BCryptPasswordEncoder());

        assertThrows(IllegalStateException.class, () -> authService.register(
                new RegisterRequest("giangvien01", "MatKhau@123", "gv01@epu.edu.vn")));
        verify(accountRepo, never()).saveAndFlush(any());
    }

    @Test
    public void shouldNotIssueTokenWhenDatabaseSaveFails() throws Exception {
        AccountRepository accountRepo = mock(AccountRepository.class);
        when(accountRepo.findByUsername(anyString())).thenReturn(Optional.empty());
        when(accountRepo.findByEmail(anyString())).thenReturn(Optional.empty());
        when(accountRepo.saveAndFlush(any(Account.class)))
                .thenThrow(new DataAccessResourceFailureException("MySQL mất kết nối"));
        JwtService jwtService = mock(JwtService.class);

        AuthService authService = authService(accountRepo, lecturerRoleRepo(), jwtService, new BCryptPasswordEncoder());

        assertThrows(DataAccessResourceFailureException.class, () -> authService.register(
                new RegisterRequest("giangvien01", "MatKhau@123", "gv01@epu.edu.vn")));
        verify(jwtService, never()).generateToken(any(), any());
    }

    @Test
    public void shouldAllowOnlyOneOfTwoConcurrentRegistrationsWithSameUsername() throws Exception {
        // Giả lập CSDL có ràng buộc UNIQUE(username): cả hai request cùng vượt qua bước kiểm tra trùng
        // (CyclicBarrier ép chúng chạy song song), nhưng chỉ một bản ghi được lưu.
        Map<String, Account> uniqueUsernames = new ConcurrentHashMap<>();
        CyclicBarrier bothCheckedDuplicates = new CyclicBarrier(2);
        AccountRepository accountRepo = mock(AccountRepository.class);
        when(accountRepo.findByUsername(anyString())).thenReturn(Optional.empty());
        when(accountRepo.findByEmail(anyString())).thenAnswer(inv -> {
            bothCheckedDuplicates.await(5, TimeUnit.SECONDS);
            return Optional.empty();
        });
        when(accountRepo.saveAndFlush(any(Account.class))).thenAnswer(inv -> {
            Account account = inv.getArgument(0);
            if (uniqueUsernames.putIfAbsent(account.getUsername(), account) != null) {
                throw new DataIntegrityViolationException("Duplicate entry for key 'username'");
            }
            return account;
        });
        AuthService authService = authService(accountRepo, lecturerRoleRepo(), createConfiguredJwtService(),
                new BCryptPasswordEncoder());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<AuthResponse>> results = new ArrayList<>();
            results.add(pool.submit(() -> authService.register(
                    new RegisterRequest("giangvien01", "MatKhau@123", "a@epu.edu.vn"))));
            results.add(pool.submit(() -> authService.register(
                    new RegisterRequest("giangvien01", "MatKhau@456", "b@epu.edu.vn"))));

            int succeeded = 0;
            int rejected = 0;
            for (Future<AuthResponse> result : results) {
                try {
                    result.get(10, TimeUnit.SECONDS);
                    succeeded++;
                } catch (java.util.concurrent.ExecutionException exception) {
                    assertTrue(exception.getCause() instanceof BusinessException,
                            "Vi phạm UNIQUE phải được đổi thành lỗi nghiệp vụ, không phải lỗi 500");
                    rejected++;
                }
            }
            assertEquals(1, succeeded);
            assertEquals(1, rejected);
            assertEquals(1, uniqueUsernames.size());
        } finally {
            pool.shutdownNow();
        }
    }

    // ===================== Helpers =====================

    private static AuthService authService(AccountRepository accountRepo, RoleRepository roleRepo,
            JwtService jwtService, PasswordEncoder passwordEncoder) {
        return new AuthService(accountRepo, null, jwtService, roleRepo, passwordEncoder, null);
    }

    private static RoleRepository lecturerRoleRepo() {
        Role lecturerRole = new Role();
        lecturerRole.setRoleName("LECTURER");
        RoleRepository roleRepo = mock(RoleRepository.class);
        when(roleRepo.findByRoleName("LECTURER")).thenReturn(Optional.of(lecturerRole));
        return roleRepo;
    }

    private static Account account(String username, String roleName, boolean active) {
        Role role = new Role();
        role.setRoleName(roleName);
        Account account = new Account();
        account.setUsername(username);
        account.setRole(role);
        account.setIsActive(active);
        return account;
    }

    // ===================== Cấu hình khóa ký JWT =====================

    @Test
    public void shouldRefuseToStartWithPubliclyKnownSampleSecret() throws Exception {
        JwtService jwtService = jwtServiceWithSecret(TEST_SECRET_KEY); // khóa mẫu từng ghi cứng trong cấu hình
        IllegalStateException exception = assertThrows(IllegalStateException.class, jwtService::validateSecretKey);
        assertTrue(exception.getMessage().contains("khóa mẫu công khai"));
    }

    @Test
    public void shouldRefuseToStartWithSecretShorterThan256Bits() throws Exception {
        JwtService jwtService = jwtServiceWithSecret("c2hvcnQtc2VjcmV0"); // "short-secret" = 12 byte
        assertThrows(IllegalStateException.class, jwtService::validateSecretKey);
    }

    @Test
    public void shouldAcceptStrongConfiguredSecret() throws Exception {
        JwtService jwtService = jwtServiceWithSecret(OTHER_SECRET_KEY);
        jwtService.validateSecretKey();
        String token = jwtService.generateToken(account("strong", "LECTURER", true));
        assertTrue(jwtService.isTokenValid(token, account("strong", "LECTURER", true)));
    }

    @Test
    public void shouldGenerateRandomSecretWhenNoneConfiguredSoTokensAreNotForgeable() throws Exception {
        JwtService first = jwtServiceWithSecret("");
        JwtService second = jwtServiceWithSecret(null);
        first.validateSecretKey();
        second.validateSecretKey();

        Account user = account("random", "LECTURER", true);
        String token = first.generateToken(user);
        assertTrue(first.isTokenValid(token, user));
        // Mỗi lần khởi động có khóa riêng: token của phiên này không dùng được ở phiên khác.
        assertFalse(second.isTokenValid(token, user));
        // Token ký bằng khóa mẫu công khai không còn được chấp nhận.
        String forged = Jwts.builder().setSubject("random")
                .setIssuedAt(new Date())
                .setExpiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key(TEST_SECRET_KEY), SignatureAlgorithm.HS256)
                .compact();
        assertFalse(first.isTokenValid(forged, user));
    }

    private static JwtService jwtServiceWithSecret(String secret) throws Exception {
        JwtService jwtService = new JwtService();
        Field secretField = JwtService.class.getDeclaredField("secretKey");
        secretField.setAccessible(true);
        secretField.set(jwtService, secret);
        return jwtService;
    }

    private static Key key(String base64Secret) {
        return Keys.hmacShaKeyFor(Decoders.BASE64.decode(base64Secret));
    }

    private JwtService createConfiguredJwtService() throws Exception {
        JwtService jwtService = new JwtService();
        Field secretField = JwtService.class.getDeclaredField("secretKey");
        secretField.setAccessible(true);
        secretField.set(jwtService, TEST_SECRET_KEY);
        return jwtService;
    }
}
