package io.github.muddasirr.ledgerline.security;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import io.github.muddasirr.ledgerline.LedgerProperties;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Issues local tokens for demos. Only exists when {@code ledgerline.security.dev-tokens=true}. */
@RestController
@ConditionalOnProperty(name = "ledgerline.security.dev-tokens", havingValue = "true")
public class DevTokenController {

    private final JwtEncoder encoder;
    private final Clock clock;
    private final LedgerProperties props;

    public DevTokenController(JwtEncoder encoder, Clock clock, LedgerProperties props) {
        this.encoder = encoder;
        this.clock = clock;
        this.props = props;
    }

    public record TokenRequest(@NotBlank String subject, @NotEmpty List<String> scopes) {}

    @PostMapping("/dev/token")
    Map<String, Object> token(@Valid @RequestBody TokenRequest request) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(LocalJwtConfig.ISSUER)
                .subject(request.subject())
                .issuedAt(now)
                .expiresAt(now.plus(props.security().devTokenTtl()))
                .claim("scope", String.join(" ", request.scopes()))
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
        return Map.of("access_token", token, "token_type", "Bearer",
                "expires_in", props.security().devTokenTtl().toSeconds());
    }
}
