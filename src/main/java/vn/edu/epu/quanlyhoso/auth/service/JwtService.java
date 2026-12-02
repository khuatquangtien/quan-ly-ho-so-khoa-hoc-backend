package vn.edu.epu.quanlyhoso.auth.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value; 
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import java.security.Key;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

@Service
public class JwtService {

    // Tiêm cấu hình từ file application.properties vào biến secretKey
    @Value("${application.security.jwt.secret-key}")
    private String secretKey;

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
