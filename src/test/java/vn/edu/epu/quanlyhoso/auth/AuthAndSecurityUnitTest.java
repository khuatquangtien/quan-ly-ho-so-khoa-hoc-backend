package vn.edu.epu.quanlyhoso.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jsonwebtoken.security.SignatureException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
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
import vn.edu.epu.quanlyhoso.lecturer.repository.LecturerRepository;

/**
 * Kiểm thử đơn vị cho bảo mật xác thực: BCrypt Hashing, JWT Token, Input Validation và AuthService.
 */
public class AuthAndSecurityUnitTest {

    private static final String TEST_SECRET_KEY =
            "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";

    @Test
    public void shouldHashPasswordWithBCryptSaltAndVerifyCorrectly() {
        PasswordEncoder encoder = new BCryptPasswordEncoder();
        String rawPassword = "StrongPassword@2026";

        String hash1 = encoder.encode(rawPassword);
        String hash2 = encoder.encode(rawPassword);

        assertNotEquals(rawPassword, hash1, "Mật khẩu tuyệt đối không được lưu dạng plain-text");
        assertNotEquals(hash1, hash2, "BCrypt phải sinh salt ngẫu nhiên khác nhau mỗi lần băm");
        assertTrue(hash1.startsWith("$2a$10$"), "Chuỗi băm BCrypt phải có tiền tố chuẩn $2a$10$");
        assertTrue(encoder.matches(rawPassword, hash1));
        assertFalse(encoder.matches("WrongPassword", hash1));
    }

    @Test
    public void shouldGenerateValidateAndRejectTamperedJwtToken() throws Exception {
        JwtService jwtService = createConfiguredJwtService();

        Role role = new Role();
        role.setRoleName("ADMIN");
        Account account = new Account();
        account.setUsername("admin_system");
        account.setRole(role);
        account.setIsActive(true);

        Map<String, Object> claims = new HashMap<>();
        claims.put("role", "ADMIN");
        String token = jwtService.generateToken(claims, account);

        assertEquals("admin_system", jwtService.extractUsername(token));
        assertTrue(jwtService.isTokenValid(token, account));

        // Giả mạo chữ ký ở phần cuối của JWT
        String tamperedToken = token.substring(0, token.length() - 4) + "AAAA";
        assertThrows(SignatureException.class, () -> jwtService.extractUsername(tamperedToken),
                "Token bị sửa đổi chữ ký phải bị từ chối");
    }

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

    @Test
    public void shouldRegisterNewAccountWithHashedPasswordAndLecturerRole() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
        AtomicReference<Account> savedAccountRef = new AtomicReference<>();

        Role lecturerRole = new Role();
        lecturerRole.setRoleName("LECTURER");

        AccountRepository accountRepo = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[] { AccountRepository.class },
                (proxy, method, args) -> {
                    if ("findByUsername".equals(method.getName()) || "findByEmail".equals(method.getName())) {
                        return Optional.empty();
                    }
                    if ("save".equals(method.getName())) {
                        Account acc = (Account) args[0];
                        savedAccountRef.set(acc);
                        return acc;
                    }
                    return null;
                });

        RoleRepository roleRepo = (RoleRepository) Proxy.newProxyInstance(
                RoleRepository.class.getClassLoader(),
                new Class<?>[] { RoleRepository.class },
                (proxy, method, args) -> "findByRoleName".equals(method.getName())
                        ? Optional.of(lecturerRole)
                        : Optional.empty());

        LecturerRepository lecturerRepo = (LecturerRepository) Proxy.newProxyInstance(
                LecturerRepository.class.getClassLoader(),
                new Class<?>[] { LecturerRepository.class },
                (proxy, method, args) -> Optional.empty());

        AuthService authService = new AuthService(
                accountRepo, null, jwtService, roleRepo, passwordEncoder, lecturerRepo);

        RegisterRequest req = new RegisterRequest("giangvien01", "MatKhau@123", "gv01@epu.edu.vn");
        AuthResponse response = authService.register(req);

        assertEquals("LECTURER", response.getRole());
        assertEquals("giangvien01", jwtService.extractUsername(response.getToken()));
        assertTrue(passwordEncoder.matches("MatKhau@123", savedAccountRef.get().getPassword()),
                "Mật khẩu lưu vào DB phải là bản băm BCrypt");
    }

    @Test
    public void shouldRejectDuplicateUsernameOnRegister() throws Exception {
        JwtService jwtService = createConfiguredJwtService();
        Account existing = new Account();
        existing.setUsername("admin_system");

        AccountRepository accountRepo = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[] { AccountRepository.class },
                (proxy, method, args) -> "findByUsername".equals(method.getName())
                        ? Optional.of(existing)
                        : Optional.empty());

        AuthService authService = new AuthService(
                accountRepo, null, jwtService, null, new BCryptPasswordEncoder(), null);

        RegisterRequest duplicateReq = new RegisterRequest("admin_system", "MatKhau@123", "dup@epu.edu.vn");
        assertThrows(BusinessException.class, () -> authService.register(duplicateReq));
    }

    private JwtService createConfiguredJwtService() throws Exception {
        JwtService jwtService = new JwtService();
        Field secretField = JwtService.class.getDeclaredField("secretKey");
        secretField.setAccessible(true);
        secretField.set(jwtService, TEST_SECRET_KEY);
        return jwtService;
    }
}
