package com.smartbuilding.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.smartbuilding.security.Public;
import com.smartbuilding.security.RequireRole;
import java.lang.reflect.Method;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/**
 * /api/readings/latest n'est pas plus ouvert que /api/readings : jeton RS256 valide exigé par
 * SecurityFilter (pas de @Public), même exigence de rôle. Le modèle IAM n'a pas de portée par bâtiment
 * (jeton : username, name, role) : aucune des deux routes ne filtre par bâtiment.
 */
class ReadingResourceAccessTest {

    private static String roleOf(Method method) {
        RequireRole onMethod = method.getAnnotation(RequireRole.class);
        RequireRole onClass = ReadingResource.class.getAnnotation(RequireRole.class);
        return onMethod != null ? onMethod.value() : onClass != null ? onClass.value() : null;
    }

    @Test
    void latest_requiresAuthentication_likeTheExistingReadingsRoute() throws Exception {
        Method latest = ReadingResource.class.getMethod("getLatestPerSensor", int.class,
                jakarta.ws.rs.core.SecurityContext.class);
        Method readings = ReadingResource.class.getMethod("getReadings", int.class, String.class,
                jakarta.ws.rs.core.SecurityContext.class);

        assertFalse(ReadingResource.class.isAnnotationPresent(Public.class));
        assertFalse(latest.isAnnotationPresent(Public.class), "/readings/latest ne doit pas être public");
        assertEquals(Objects.toString(roleOf(readings)), Objects.toString(roleOf(latest)));
    }
}
