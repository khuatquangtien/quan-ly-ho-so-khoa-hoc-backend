package vn.edu.epu.quanlyhoso.auth.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import java.security.Key;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

@Service
public class JwtService {

    private static final Logger LOGGER = LoggerFactory.getLogger(JwtService.class);
    /** HS256 cần khóa tối thiểu 256 bit. */
    static final int MIN_KEY_BYTES = 32;
    /**
     * Khóa mẫu công khai trên nhiều bài hướng dẫn (trước đây ghi cứng trong application.properties).
     * Ai biết chuỗi này đều ký được token ADMIN giả, nên bị cấm dùng.
     */
    static final String KNOWN_PUBLIC_SAMPLE_KEY =
            "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";

    // Khóa ký JWT (Base64) lấy từ biến môi trường JWT_SECRET, không lưu trong mã nguồn.
    @Value("${application.security.jwt.secret-key:}")
    private String secretKey;

    /**
     * Kiểm tra khóa ký khi khởi động: thiếu khóa thì sinh khóa ngẫu nhiên (token mất hiệu lực khi khởi động lại);
     * khóa yếu hoặc khóa mẫu công khai thì dừng ứng dụng thay vì chạy với cấu hình không an toàn.
     */
    @PostConstruct
    public void validateSecretKey() {
        if (secretKey == null || secretKey.isBlank()) {
            byte[] random = new byte[MIN_KEY_BYTES];
            new SecureRandom().nextBytes(random);
            secretKey = Base64.getEncoder().encodeToString(random);
            LOGGER.warn("Chưa cấu hình JWT_SECRET: dùng khóa ngẫu nhiên tạm thời, mọi token sẽ mất hiệu lực khi "
                    + "khởi động lại. Môi trường thật phải đặt JWT_SECRET (Base64, >= 32 byte).");
            return;
        }
        if (KNOWN_PUBLIC_SAMPLE_KEY.equalsIgnoreCase(secretKey.trim())) {
            throw new IllegalStateException("JWT_SECRET đang là khóa mẫu công khai, hãy tạo khóa bí mật mới");
        }
        byte[] decoded;
        try {
            decoded = Decoders.BASE64.decode(secretKey);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("JWT_SECRET phải là chuỗi Base64", exception);
        }
        if (decoded.length < MIN_KEY_BYTES) {
            throw new IllegalStateException("JWT_SECRET quá ngắn: cần tối thiểu " + MIN_KEY_BYTES + " byte (256 bit)");
        }
    }

    // 1. Lấy tên User (username) từ trong cục Token ra
    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    // 2. Hàm chính: Sản xuất Token mới cho User khi đăng nhập thành công
    public String generateToken(UserDetails userDetails) {
        return generateToken(new HashMap<>(), userDetails);
    }

    public String generateToken(Map<String, Object> extraClaims, UserDetails userDetails) {
        return Jwts.builder()
                   .setClaims(extraClaims)
                   .setSubject(userDetails.getUsername())
                   .setIssuedAt(new Date(System.currentTimeMillis()))
                   .setExpiration(new Date(System.currentTimeMillis() + 1000 * 60 * 60 * 24)) // Hạn sử dụng: 24 giờ
                   .signWith(getSignInKey(), SignatureAlgorithm.HS256)
                   .compact();
    }

    // 3. Hàm soi vé giả: Kiểm tra xem Token còn hạn không và có đúng của User đó không
    //    Token bị sửa, hết hạn, thiếu subject hoặc tài khoản đã bị vô hiệu hóa đều trả về false (không ném lỗi).
    public boolean isTokenValid(String token, UserDetails userDetails) {
        try {
            final String username = extractUsername(token);
            return username != null
                    && username.equals(userDetails.getUsername())
                    && userDetails.isEnabled()
                    && !isTokenExpired(token);
        } catch (JwtException | IllegalArgumentException exception) {
            return false;
        }
    }

    private boolean isTokenExpired(String token) {
        return extractExpiration(token).before(new Date());
    }

    private Date extractExpiration(String token) {
        return extractClaim(token, Claims::getExpiration);
    }

    public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    private Claims extractAllClaims(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(getSignInKey())
                .build()
                .parseClaimsJws(token)
                .getBody();
    }

    // Thuật toán tạo chìa khóa từ chuỗi secretKey đã được Inject
    private Key getSignInKey() {
        // CHÚ Ý: Đổi từ biến cũ SECRET_KEY sang biến mới secretKey
        byte[] keyBytes = Decoders.BASE64.decode(secretKey);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
