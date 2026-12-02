# AGENTS.md — joutio-console

Console d'**exploitation Axon**, équivalent open source de l'Axoniq Platform : elle reçoit les
instantanés des agents du SDK, montre l'état des processors, des segments et des DLQ, et relaie
les actions (retry, purge, pause, replay, split/merge) en les **auditant**. Surface REST **admin**
dédiée (exception actée, [architecture](../../docs/architecture.md#surfaces)), consommée par
`joutio-web-console`. Package `com.joutio.console`, base `joutio_console`, port local 8094.

Lire : `../../AGENTS.md`, la section console du SDK (`libraries/joutio-sdk/AGENTS.md`).

## Architecture

- **Pas de runtime Axon** : dépend de `joutio-microservice-autoconfigure` (web, OAuth2, M2M,
  observabilité) **sans** le starter Axon. `ExceptionAutoConfiguration` du SDK est exclue (ses
  intercepteurs visent les bus) : la gestion d'erreurs est celle de Spring. Pas de label
  `component: axon` dans GitOps.
- **État courant seulement** :
  - tables `console_instance` (dont `token_owner`, l'`owner` du pod dans `token_entry`), `console_processor`,
    `console_segment` (dont le lag), `console_audit` ;
  - données partagées par les répliques d'un service, gardées une fois par application et processor (écriture
    idempotente, `on conflict`) : `console_segment_claim` (claims du token store) et `console_dlq_stat` (taille de la
    DLQ, table partagée) ;
  - l'ingestion remplace les processors et segments de l'instance ;
  - `ConsoleCleanupService` supprime les instances muettes depuis 10 min, puis claims et DLQ des applications sans
    instance ;
  - les séries temporelles viennent de Prometheus (`joutio.console.prometheus.url`, vide en local =
    désactivé).
- **Vue cluster** (`ProcessorClusterService`) : un processor sur toutes ses répliques, segment → pod par
  `token_owner`, segments libres, claims figés (non renouvelés depuis `joutio.console.claims.stale-after`, 60 s),
  threads libres, lag, progression du replay (position courante / position de reset). `ClaimHealthMetrics` publie
  `joutio.console.segment.claims.stale` et `.unclaimed` (tags `target_application`, `processor`).
- **Actions** : relais M2M (`RestTemplate` OAuth2 `server-client`) vers `/internal/console/**` (`InstanceCalls` : à
  l'adresse du pod, sinon à l'URL du Service `joutio.console.services.urls`), puis ligne d'audit (acteur JWT, action,
  cible, résultat). DLQ, event store et deadlines se traitent sur n'importe quelle réplique.
- **Replay** (`ProcessorReplayService`) : pause partout, attente de l'arrêt effectif (30 s), reset depuis une seule
  réplique, redémarrage partout même en cas d'échec ; une ligne d'audit `REPLAY_PROCESSOR`.
  Détail : [console-axon](../../docs/ops/console-axon.md).

## Surface REST

| Endpoint | Accès | Rôle |
|---|---|---|
| `POST /internal/ingest/snapshot` | JWT M2M, jamais exposé par l'ingress | instantané d'un agent (`v2`), `204` |
| `GET /api/console/version`, `/dashboard` | `ROLE_ADMIN` | version ; tableau de bord (réplicas, processors, DLQ, débits, volumétrie) |
| `GET /api/console/applications[/{application}]` | `ROLE_ADMIN` | instances ; détail (handlers lus dans le membre local de `/internal/console/members`, processors) |
| `GET /api/console/processors?application=` | `ROLE_ADMIN` | processors, une ligne par instance |
| `GET /api/console/processors/{application}/{name}` | `ROLE_ADMIN` | vue cluster : instances, segments, claims, threads libres, lag, replay |
| `GET /api/console/processors/{application}/{instanceId}/{name}` | `ROLE_ADMIN` | processor d'un pod, ses segments |
| `GET /api/console/metrics/applications/{application}` · `/processors/{application}/{name}` · `/messages/{application}` `?range=1h\|6h\|24h` | `ROLE_ADMIN` | séries Prometheus (requêtes fixes) ; processor : traités, durée p90, DLQ, lag par segment, âge p95, replay |
| `GET /api/console/commands/in-flight?application=` | `ROLE_ADMIN` | commandes en cours par type |
| `GET /api/console/search/events?application=&aggregateId=` · `/events/by-type` · `/event-types` · `/snapshots` | `ROLE_ADMIN` | lecture de l'event store |
| `GET /api/console/scheduled-events?application=` | `ROLE_ADMIN` | deadlines persistantes |
| `GET /api/console/dlq` | `ROLE_ADMIN` | une file par application et processor |
| `GET /api/console/dlq/{application}/{processor}/sequences?page=&size=&cause=&enqueuedBefore=&minAttempts=` | `ROLE_ADMIN` | séquences filtrées, contenu et métadonnées |
| `GET /api/console/users`, `/audit?page=&size=` | `ROLE_ADMIN` | admins et acteurs, journal d'audit |
| `POST …/actions/dlq/{application}/{processor}/sequences/{sequenceId}/retry` · `DELETE …/sequences/{sequenceId}` · `POST …/retry?cause=&enqueuedBefore=&minAttempts=` · `POST …/clear` | `ROLE_ADMIN` + audit | DLQ : relance d'une séquence, suppression, relance en masse, purge |
| `POST …/actions/processors/{application}/{instanceId}/{name}/{pause\|start}` | `ROLE_ADMIN` + audit | cycle de vie sur un pod |
| `POST …/actions/processors/{application}/{instanceId}/{name}/segments/{segmentId}/{split\|merge}` | `ROLE_ADMIN` + audit | segments |
| `POST …/actions/processors/{application}/{name}/{pause-all\|start-all}` | `ROLE_ADMIN` + audit | cycle de vie sur toutes les répliques |
| `POST …/actions/processors/{application}/{name}/replay` | `ROLE_ADMIN` + audit | replay en un geste (`{"position":"TAIL\|HEAD\|INSTANT","instant":…}`) |
| `POST …/actions/processors/{application}/{name}/segments/{segmentId}/release` | `ROLE_ADMIN` + audit | libère le segment sur le pod qui le tient |
| `DELETE …/actions/scheduled-events/{application}/{taskName}/{taskInstance}` | `ROLE_ADMIN` + audit | annule une deadline |

## Déploiement

- `devops/joutio-gitops/apps/console/`.
- Hôte partagé `console.joutio.com` : l'ingress de la SPA envoie `/api/console` ici ;
  `/internal/**` et `/actuator/**` restent internes.
- Client OIDC public `console` déclaré dans identity.
- Secret `joutio-console-secret` (`seal-secrets.sh console`).

## Commandes

```bash
mvn -pl joutio-console-infrastructure test
```
