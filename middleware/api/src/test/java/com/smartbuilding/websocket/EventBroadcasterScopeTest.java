package com.smartbuilding.websocket;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.SensorReading;
import com.smartbuilding.events.ActuatorChanged;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.events.ReadingSaved;
import com.smartbuilding.security.BuildingScope;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Diffusion WebSocket : chaque session ne reçoit que les événements des bâtiments de son périmètre. */
class EventBroadcasterScopeTest {

    /** Session simulée : messages reçus et propriétés (périmètre posé à l'ouverture). */
    private static Session session(String id, BuildingScope scope, List<String> received) {
        Map<String, Object> props = new HashMap<>();
        if (scope != null) {
            props.put(BuildingScope.SESSION_PROPERTY, scope);
        }
        RemoteEndpoint.Async async = (RemoteEndpoint.Async) Proxy.newProxyInstance(
                RemoteEndpoint.Async.class.getClassLoader(), new Class<?>[] {RemoteEndpoint.Async.class},
                (p, m, a) -> { if ("sendText".equals(m.getName())) { received.add((String) a[0]); } return null; });
        return (Session) Proxy.newProxyInstance(Session.class.getClassLoader(), new Class<?>[] {Session.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUserProperties" -> props;
                    case "isOpen" -> true;
                    case "getAsyncRemote" -> async;
                    case "getId" -> id;
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == a[0];
                    default -> null;
                });
    }

    @Test
    void eachSessionReceivesOnlyItsBuildings() {
        EventBroadcaster broadcaster = new EventBroadcaster();
        List<String> admin = new ArrayList<>();
        List<String> occupant1 = new ArrayList<>();
        List<String> occupantNone = new ArrayList<>();
        List<String> noScope = new ArrayList<>();
        broadcaster.addSession(session("admin", BuildingScope.all(), admin));
        broadcaster.addSession(session("occ1", BuildingScope.of(Set.of("building-1")), occupant1));
        broadcaster.addSession(session("occ0", BuildingScope.none(), occupantNone));
        broadcaster.addSession(session("sans", null, noScope));

        SensorReading r1 = new SensorReading();
        r1.setBuildingId("building-1");
        r1.setRoomId("101");
        SensorReading r2 = new SensorReading();
        r2.setBuildingId("building-2");
        r2.setRoomId("201b");
        broadcaster.onReadingSaved(new ReadingSaved(r1));
        broadcaster.onReadingSaved(new ReadingSaved(r2));
        Incident fire = new Incident();
        fire.setBuildingId("building-2");
        fire.setRoomId("201b");
        broadcaster.onIncidentChanged(new IncidentChanged(fire, "CREATED"));
        broadcaster.onActuatorChanged(new ActuatorChanged(Map.of("buildingId", "building-1", "roomId", "101")));

        assertEquals(4, admin.size(), "ADMIN : tout");
        assertEquals(2, occupant1.size(), "OCCUPANT building-1 : mesure et actionneur de building-1");
        assertEquals(0, occupantNone.size(), "OCCUPANT sans bâtiment : rien");
        assertEquals(0, noScope.size(), "session sans périmètre : rien");
    }
}
