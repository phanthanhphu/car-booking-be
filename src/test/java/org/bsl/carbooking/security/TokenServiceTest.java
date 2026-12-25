package org.bsl.carbooking.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bsl.carbooking.model.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.file.Files;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

class TokenServiceTest {
    @TempDir Path tempDir;

    @Test
    void startsWithoutSecretInLocalEnvironmentAndSignsTokens() {
        MockEnvironment environment=new MockEnvironment().withProperty("app.jwt-persist-local-key","false");
        TokenService service=new TokenService(new ObjectMapper(),"",480,environment);
        User user=new User();
        user.setId("test-id");
        user.setUsername("local-user");
        String token=service.generate(user);
        assertNotNull(service.parse(token));
        // Key is unique to the running instance, not committed in configuration.
        TokenService otherInstance=new TokenService(new ObjectMapper(),"",480,environment);
        assertNull(otherInstance.parse(token));
    }

    @Test
    void persistentLocalKeyPreservesTokenAcrossBackendRestart() {
        MockEnvironment environment=new MockEnvironment().withProperty("app.jwt-local-key-file",tempDir.resolve("jwt.key").toString());
        User user=new User();
        user.setUsername("local-restart");
        user.setId("local-id");
        String token=new TokenService(new ObjectMapper(),"",480,environment).generate(user);
        TokenService restarted=new TokenService(new ObjectMapper(),"",480,environment);
        assertNotNull(restarted.parse(token));
        assertNull(restarted.parse(token+"invalid"));
        String expired=new TokenService(new ObjectMapper(),"",-1,environment).generate(user);
        assertNull(restarted.parse(expired));
        MockEnvironment other=new MockEnvironment().withProperty("app.jwt-local-key-file",tempDir.resolve("other.key").toString());
        assertNull(new TokenService(new ObjectMapper(),"",480,other).parse(token));
    }

    @Test
    void invalidPersistedKeyFailsClosed() throws Exception {
        Path key=tempDir.resolve("invalid.key");
        Files.write(key,new byte[]{1,2,3});
        MockEnvironment environment=new MockEnvironment().withProperty("app.jwt-local-key-file",key.toString());
        assertThrows(IllegalStateException.class,()->new TokenService(new ObjectMapper(),"",480,environment));
        assertArrayEquals(new byte[]{1,2,3},Files.readAllBytes(key));
    }

    @Test
    void configuredSecretPreservesTokenAcrossBackendRestart() {
        String key="test-only-key-0123456789abcdef0123456789abcdef";
        User user=new User();
        user.setUsername("restart-test");
        user.setId("restart-test-id");
        TokenService before=new TokenService(new ObjectMapper(),key,480,new MockEnvironment());
        String token=before.generate(user);
        TokenService after=new TokenService(new ObjectMapper(),key,480,new MockEnvironment());
        assertNotNull(after.parse(token));
        TokenService different=new TokenService(new ObjectMapper(),key+"changed",480,new MockEnvironment());
        assertNull(different.parse(token));
    }

    @Test
    void productionRejectsMissingSecret() {
        MockEnvironment environment=new MockEnvironment();
        environment.setActiveProfiles("prod");
        assertThrows(IllegalStateException.class,
                () -> new TokenService(new ObjectMapper(),"",480,environment));
    }

    @Test
    void productionAcceptsConfiguredStrongSecret() {
        MockEnvironment environment=new MockEnvironment();
        environment.setActiveProfiles("production");
        String key="0123456789abcdef0123456789abcdef";
        TokenService service=new TokenService(new ObjectMapper(),key,480,environment);
        User user=new User();
        user.setUsername("production-user");
        assertNotNull(service.parse(service.generate(user)));
    }

    @Test
    void productionRejectsShortSecret() {
        MockEnvironment environment=new MockEnvironment();
        environment.setActiveProfiles("prod");
        assertThrows(IllegalStateException.class,
                () -> new TokenService(new ObjectMapper(),"short",480,environment));
    }
}
