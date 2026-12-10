package nl.metafactory.aicontrol.specqueue.runner;

import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

/**
 * Always sends the runner identity; never reads the SecurityContext, so a user token can neither be relayed nor leak.
 * A request carrying the {@link #ON_BEHALF_OF} attribute gets a runner token that also names that user.
 */
public class RunnerTokenFilter implements ExchangeFilterFunction {

    /** Request attribute ({@link RunnerTokenIssuer.OnBehalfOf}) with the user a runner call is made for. */
    public static final String ON_BEHALF_OF = RunnerTokenFilter.class.getName() + ".onBehalfOf";

    private final RunnerTokenIssuer issuer;

    public RunnerTokenFilter(RunnerTokenIssuer issuer) {
        this.issuer = issuer;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return Mono.defer(() -> {
            String token = request.attribute(ON_BEHALF_OF)
                    .filter(RunnerTokenIssuer.OnBehalfOf.class::isInstance)
                    .map(RunnerTokenIssuer.OnBehalfOf.class::cast)
                    .map(issuer::issueToken)
                    .orElseGet(issuer::issueToken);
            return next.exchange(ClientRequest.from(request)
                    .headers(h -> h.set(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .build());
        });
    }
}
