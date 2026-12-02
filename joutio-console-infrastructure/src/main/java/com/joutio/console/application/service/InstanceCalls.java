package com.joutio.console.application.service;

import com.joutio.console.infrastructure.out.client.ServiceActionClient;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleInstanceEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleInstanceJpaRepository;
import org.springframework.stereotype.Component;
import java.util.Optional;

/**
 * Appels à l'API interne d'un service : à l'adresse du pod quand l'agent l'a donnée (ciblage d'une réplique), sinon
 * à l'URL du Service. Les données partagées par les répliques (DLQ, event store) se lisent sur n'importe lequel.
 */
@Component
public class InstanceCalls {

    private final ServiceActionClient client;
    private final ConsoleInstanceJpaRepository instanceRepository;

    public InstanceCalls(ServiceActionClient client, ConsoleInstanceJpaRepository instanceRepository) {
        this.client = client;
        this.instanceRepository = instanceRepository;
    }

    public String get(String application, String instanceId, String path) {
        return address(application, instanceId)
                .map(address -> client.getAt(address, path))
                .orElseGet(() -> client.get(application, path));
    }

    public String post(String application, String instanceId, String path) {
        return address(application, instanceId)
                .map(address -> client.postAt(address, path))
                .orElseGet(() -> client.post(application, path));
    }

    public String post(String application, String instanceId, String path, Object body) {
        return address(application, instanceId)
                .map(address -> client.postAt(address, path, body))
                .orElseGet(() -> client.post(application, path, body));
    }

    public String delete(String application, String instanceId, String path) {
        return address(application, instanceId)
                .map(address -> client.deleteAt(address, path))
                .orElseGet(() -> client.delete(application, path));
    }

    /** Appel sur n'importe quelle réplique, pour une donnée partagée. */
    public String getAny(String application, String path) {
        return client.get(application, path);
    }

    public String postAny(String application, String path) {
        return client.post(application, path);
    }

    public String deleteAny(String application, String path) {
        return client.delete(application, path);
    }

    private Optional<String> address(String application, String instanceId) {
        if (instanceId == null) {
            return Optional.empty();
        }
        return instanceRepository.findByApplicationAndInstanceId(application, instanceId)
                .map(ConsoleInstanceEntity::getAddress)
                .filter(address -> !address.isBlank());
    }
}
