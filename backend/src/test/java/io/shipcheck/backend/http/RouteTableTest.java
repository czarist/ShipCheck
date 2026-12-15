package io.shipcheck.backend.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class RouteTableTest {

    /*
     * Fixtures are interfaces on purpose: Quarkus indexes the test classes and would turn
     * annotated classes into real resources of the application under test.
     */
    @Path("/api/v1/things")
    public interface Things {
        @GET
        String list();

        @POST
        @Consumes("application/json; charset=utf-8")
        String create(String body);

        @GET
        @Path("/{id}")
        String one();

        @PUT
        @Path("/{id}")
        @Consumes({"application/json", "text/plain"})
        String replace(String body);

        @DELETE
        @Path("/{id}")
        @Consumes("application/json")
        void delete();

        @PATCH
        @Path("/{id:\\d+}/state")
        @Consumes("application/merge-patch+json")
        String patch(String body);

        String notAnOperation();
    }

    @Path("/")
    public interface Root {
        @GET
        String root();
    }

    public interface NotAResource {
        @GET
        String ignored();
    }

    private final RouteTable table = RouteTable.of(List.of(Things.class, Root.class, NotAResource.class));

    @Test
    void givenAnExistingOperation_whenMatched_thenTheRouteIsFound() {
        RouteTable.Found found = assertInstanceOf(RouteTable.Found.class, table.match("GET", "/api/v1/things"));

        assertEquals("GET", found.route().method());
        assertEquals("/api/v1/things", found.route().template());
        assertFalse(found.route().takesBody());
    }

    @Test
    void givenAPathTemplate_whenMatched_thenOneSegmentFillsTheParameter() {
        assertInstanceOf(RouteTable.Found.class, table.match("GET", "/api/v1/things/42"));
        assertInstanceOf(RouteTable.Found.class, table.match("GET", "/api/v1/things/some-name"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v1/things/42/extra"));
    }

    @Test
    void givenAParameterWithARegex_whenMatched_thenOnlyThatShapeMatches() {
        assertInstanceOf(RouteTable.Found.class, table.match("PATCH", "/api/v1/things/42/state"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("PATCH", "/api/v1/things/abc/state"));
    }

    @Test
    void givenAnOperationThatReadsABody_whenMatched_thenItDeclaresTheMediaTypeWithoutParameters() {
        RouteTable.Route route =
                assertInstanceOf(RouteTable.Found.class, table.match("POST", "/api/v1/things")).route();

        assertTrue(route.takesBody());
        assertEquals(List.of("application/json"), route.consumes());
    }

    @Test
    void givenSeveralMediaTypes_whenRead_thenTheyKeepTheirOrderAndAreLowerCase() {
        RouteTable.Route route =
                assertInstanceOf(RouteTable.Found.class, table.match("PUT", "/api/v1/things/1")).route();

        assertEquals(List.of("application/json", "text/plain"), route.consumes());
    }

    @Test
    void givenAMethodWithoutABody_whenItDeclaresConsumes_thenTheDeclarationIsIgnored() {
        RouteTable.Route route =
                assertInstanceOf(RouteTable.Found.class, table.match("DELETE", "/api/v1/things/1")).route();

        assertFalse(route.takesBody());
    }

    @Test
    void givenAPathWithOtherMethods_whenMatched_thenTheMethodIsNotAllowedAndTheAllowedOnesAreInOrder() {
        RouteTable.MethodNotAllowed notAllowed =
                assertInstanceOf(RouteTable.MethodNotAllowed.class, table.match("PATCH", "/api/v1/things/1"));

        assertEquals(List.of("GET", "PUT", "DELETE"), notAllowed.allowed());
    }

    @Test
    void givenAnUnknownMethod_whenMatched_thenItIsNotAllowedToo() {
        RouteTable.MethodNotAllowed notAllowed =
                assertInstanceOf(RouteTable.MethodNotAllowed.class, table.match("FOO", "/api/v1/things"));

        assertEquals(List.of("GET", "POST"), notAllowed.allowed());
    }

    @Test
    void givenAnUnknownPath_whenMatched_thenItIsNotFound() {
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v1/nothing"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v2/things"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", ""));
    }

    @Test
    void givenPathsThatOnlyLookLikeAnOperation_whenMatched_thenTheyAreNotFound() {
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v1/things/"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "//api/v1/things"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v1/./things"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v1/things;x=1"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/api/v1/%74hings"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/API/V1/THINGS"));
    }

    @Test
    void givenTheRootResource_whenMatched_thenOnlyTheRootPathMatches() {
        assertInstanceOf(RouteTable.Found.class, table.match("GET", "/"));
        assertInstanceOf(RouteTable.NotFound.class, table.match("GET", "/x"));
    }

    @Test
    void givenAClassWithoutPath_whenRead_thenItContributesNoOperation() {
        assertTrue(table.routes().stream().noneMatch(route -> route.template().contains("ignored")));
        assertEquals(7, table.routes().size());
    }

    @Test
    void givenKnownMethods_whenOrdered_thenTheCanonicalOrderApplies() {
        assertTrue(RouteTable.order("GET") < RouteTable.order("POST"));
        assertTrue(RouteTable.order("PUT") < RouteTable.order("PATCH"));
        assertTrue(RouteTable.order("DELETE") < RouteTable.order("OPTIONS"));
        assertTrue(RouteTable.order("OPTIONS") < RouteTable.order("TEAPOT"));
    }

    @Test
    void givenUnbalancedBraces_whenCompiled_thenItFails() {
        assertThrows(IllegalArgumentException.class, () -> RouteTable.compile("/a/{id"));
    }
}
