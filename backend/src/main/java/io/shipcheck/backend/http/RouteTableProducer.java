package io.shipcheck.backend.http;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.Path;
import java.util.List;

/** Builds the {@link RouteTable} from the JAX-RS resource beans that exist in this application. */
@ApplicationScoped
public class RouteTableProducer {

    @Inject
    BeanManager beanManager;

    @Produces
    @Singleton
    RouteTable routeTable() {
        List<Class<?>> resources = beanManager.getBeans(Object.class, Any.Literal.INSTANCE).stream()
                .map(Bean::getBeanClass)
                .filter(type -> type.isAnnotationPresent(Path.class))
                .<Class<?>>map(type -> type)
                .toList();
        return RouteTable.of(resources);
    }
}
