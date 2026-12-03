package org.openphc.cce.receiver.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openphc.cce.receiver.config.ReferralProperties;
import org.openphc.cce.receiver.exception.GlobalExceptionHandler;
import org.openphc.cce.receiver.exception.ResourceTransformException;
import org.openphc.cce.receiver.model.RoutingResult;
import org.openphc.cce.receiver.service.*;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.HttpServerErrorException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The status codes the delivery endpoint answers with. cce-intelligence-service retries a delivery
 * answered 5xx and gives up on one answered 4xx, so a request that can never succeed must be 4xx and
 * only a genuine OpenMRS outage may be 5xx.
 */
class InboundResourceControllerStatusTest {

    private static final String PATH = "/api/v1/openmrs/fhir";

    private FhirToRestTransformer transformer;
    private OpenMrsRestClient restClient;
    private OpenMrsFhirClient fhirClient;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        transformer = mock(FhirToRestTransformer.class);
        restClient = mock(OpenMrsRestClient.class);
        fhirClient = mock(OpenMrsFhirClient.class);
        ResourceRouter router = new ResourceRouter(mock(ReferenceResolver.class), mock(ConceptResolver.class),
                mock(RequiredFieldEnricher.class), mock(PatientIdentifierEnricher.class), mock(VisitManager.class),
                transformer, restClient, fhirClient, new ReferralProperties(), mock(OpenMrsNotificationClient.class),
                mock(RecipientResolver.class));
        InboundProcessingService service = new InboundProcessingService(new BundleSplitter(), router);
        mvc = MockMvcBuilders.standaloneSetup(new InboundResourceController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private org.springframework.test.web.servlet.ResultActions deliver(String body) throws Exception {
        return mvc.perform(post(PATH).contentType("application/fhir+json").content(body));
    }

    @Test
    @DisplayName("a body that is not JSON is a 400")
    void notJson() throws Exception {
        deliver("{not json").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("FHIR_PARSING_ERROR"));
    }

    @Test
    @DisplayName("a JSON object that is no FHIR resource is a 400, and OpenMRS is not called")
    void notAResource() throws Exception {
        deliver("{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("FHIR_PARSING_ERROR"));
        deliver("[]").andExpect(status().isBadRequest());
        verifyNoInteractions(restClient, fhirClient);
    }

    @Test
    @DisplayName("a resource type the receiver cannot handle (CommunicationRequest) is a 422, and OpenMRS is not called")
    void unsupportedType() throws Exception {
        deliver("{\"resourceType\":\"CommunicationRequest\",\"status\":\"active\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.results[0].httpStatus").value(422));
        verifyNoInteractions(restClient, fhirClient, transformer);
    }

    @Test
    @DisplayName("a resource that cannot be mapped to OpenMRS is a 422, not a 503")
    void transformFailure() throws Exception {
        when(transformer.transform(any(), eq("Observation"))).thenThrow(new ResourceTransformException("no concept"));
        deliver("{\"resourceType\":\"Observation\"}").andExpect(status().isUnprocessableContent());
    }

    @Test
    @DisplayName("OpenMRS answering 5xx after the client's own retries stays a 503, so CCE retries it")
    void openMrsDownIsRetryable() throws Exception {
        when(transformer.transform(any(), eq("Observation")))
                .thenReturn(new FhirToRestTransformer.TransformResult("/obs", "{}"));
        when(restClient.create(anyString(), anyString(), anyString()))
                .thenThrow(HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "Bad Gateway", null, null, null));
        deliver("{\"resourceType\":\"Observation\"}").andExpect(status().isServiceUnavailable());
    }

    @Test
    @DisplayName("OpenMRS unreachable (failure result 502) stays a 503")
    void openMrsUnreachableIsRetryable() throws Exception {
        when(transformer.transform(any(), eq("Observation")))
                .thenReturn(new FhirToRestTransformer.TransformResult("/obs", "{}"));
        when(restClient.create(anyString(), anyString(), anyString()))
                .thenReturn(RoutingResult.failure("Observation", "REST:/obs", 502, "Connection refused"));
        deliver("{\"resourceType\":\"Observation\"}").andExpect(status().isServiceUnavailable());
    }

    @Test
    @DisplayName("GET on the delivery endpoint is a 405")
    void getIsNotAllowed() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isMethodNotAllowed());
    }

    @Test
    @DisplayName("an unknown path is a 404")
    void unknownPath() throws Exception {
        mvc.perform(post("/api/v1/no-such-path").contentType("application/json").content("{}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("an unsupported content type is a 415")
    void wrongMediaType() throws Exception {
        mvc.perform(post(PATH).contentType("text/plain").content("{}")).andExpect(status().isUnsupportedMediaType());
    }
}
