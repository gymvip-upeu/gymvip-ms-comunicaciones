# GYM VIP · Comunicaciones

Microservicio interno que desacopla el despacho de mensajes del núcleo transaccional. Registra intentos, permite consultar su resultado y aplica reglas independientes de envío y reintento.

| Capacidad | Implementación |
| --- | --- |
| WhatsApp | Adaptador Meta Cloud API, plantillas, parámetros y procesamiento de webhooks. |
| Correo | Resend, plantillas transaccionales y perfil SMTP de demostración local. |
| Simulación | Modo para CI y desarrollo sin consumir servicios externos. |
| Trazabilidad | Intento, canal, estado, resultado del proveedor, reintento y correlación. Aceptación y entrega son eventos distintos. |
| Operación | Servicio protegido por credencial de servicio, endpoints de salud y métrica Prometheus según perfil. |

## Código

Java 21 y Spring Boot 3.5.16, declarados en `pom.xml`. `api/` agrupa endpoints, `domain/` integra hoy reglas, orquestación, puertos y la entidad persistida, e `infrastructure/` contiene adaptadores, el repositorio Spring Data y protección de transporte. El código actual conserva dependencias de Spring/JPA en el dominio. La separación Clean completa forma parte de la fase de evolución.

El corte Clean de reintentos separa el modelo `RetryPayload` y el puerto puro `RetryPayloadCodec` de `JacksonRetryPayloadCodec`, su adaptador en `infrastructure/`. `WhatsAppService` recibe el puerto por constructor y conserva las decisiones de canal, contenido sensible, límite de 16 KiB y presupuesto de intentos. El adaptador conserva la configuración de Jackson y los campos del JSON persistido; el corte mantiene los contratos HTTP y las migraciones actuales.

`RetryCodecArchitectureTest` comprueba bytecode, tipos del puerto e inyección para impedir que el servicio vuelva a depender de Jackson o de su adaptador concreto. Las pruebas del codec leen snapshots históricos de ambos canales y las de reintento ejercitan el ruteo y la persistencia con H2.

El segundo corte introduce `CommunicationAttemptStore`, el puerto de persistencia que consume `WhatsAppService`, y `JpaCommunicationAttemptStore`, su adaptador. `CommunicationAttemptRepository` reside en `infrastructure/`; conserva sus consultas, bloqueo y transacciones independientes de reserva/finalización. El adaptador traduce los conflictos de reserva a `AttemptReservationConflictException` para que el servicio recupere el recibo existente sin depender de excepciones de Spring Data ni despachar otra vez. Los fallos de disponibilidad siguen propagándose como fallos de persistencia.

`AttemptStoreArchitectureTest` verifica esta frontera en el bytecode y la inyección. Las pruebas del adaptador cubren conflictos, indisponibilidad, pérdida de reserva y finalización tardía; la suite de reintentos conserva los casos concurrentes y los JSON históricos. Queda pendiente separar de `domain/` la orquestación con Spring, las transacciones y la entidad JPA. Las consultas HTTP y el webhook todavía consumen el repositorio técnico directamente; estos cortes no acreditan una separación Clean completa.

Los intentos se persisten mediante JPA y PostgreSQL, con Flyway V1–V4 y tabla de historial propia `flyway_schema_history_comms`. La configuración normal valida el esquema con Hibernate. El puerto predeterminado es `8085` y `COMMS_MODE` parte de `simulation`; el correo admite una selección independiente mediante `EMAIL_MODE`.

## Contrato interno y estados

| Ruta | Función |
| --- | --- |
| `POST /api/v1/messages/email` y `/api/v1/messages/whatsapp` | Registrar y procesar el despacho por canal. |
| `GET /api/v1/messages/templates` y `POST /api/v1/messages/templates/preview` | Catálogo y vista previa de plantillas WhatsApp. |
| `GET /api/v1/communications` y `GET /api/v1/communications/{id}` | Consulta de intentos; listado paginado con un máximo de 100 registros por página. |
| `POST /api/v1/communications/{id}/retry` | Reintento sujeto a las reglas y al contenido persistido del intento. |
| `POST /api/v1/messages/whatsapp/signup-code` | Código de autenticación mediante plantilla configurada; exige aceptación real del proveedor. |
| `GET /api/v1/channels/status` | Estado de configuración de los canales. |
| `GET /api/v1/health` y `/health` | Salud pública del servicio. |
| `GET` y `POST /api/v1/webhooks/whatsapp` | Verificación de suscripción y recepción de eventos de Meta. |

Las rutas internas requieren `X-Service-Key`, resuelto desde `COMMS_SERVICE_TOKEN`. El backend principal es responsable de autorizar al usuario y delimitar empresa y sede antes de invocar el servicio. La clave compartida permanece en servidores. Los webhooks tienen su propia verificación y firma HMAC; el modo de producción rechaza configuraciones de seguridad ausentes o de ejemplo. Prometheus, cuando está expuesto, usa un token independiente.

El ciclo distingue `SOLICITADO`, `ACEPTADO_PROVEEDOR`, `ENVIADO`, `ENTREGADO`, `LEIDO`, `FALLIDO` y `DESCONOCIDO`. Una respuesta simulada, una credencial configurada, salud `UP` o aceptación del proveedor requieren evidencias distintas de la entrega al destinatario. El estado `DESCONOCIDO` conserva la incertidumbre del despacho.

## Probar

```powershell
.\mvnw.cmd test
.\mvnw.cmd package -DskipTests
```

Consulta `src/main/resources/application.yml` y `application-mailpit-demo.yml` para perfiles y parámetros. Configura `COMMS_MODE`, la autenticación entre servicios y credenciales de proveedores por el mecanismo privado del entorno. Separa perfiles de prueba y entrega externa. La suscripción del proveedor, CORS, secreto de firma y cuotas se validan en su entorno autorizado. Los logs de pruebas solo usan destinatarios sintéticos.

La integración con Azure está en las plantillas del backend y los operadores de imagen del microservicio. Verifica el digest, el estado del servicio interno y el resultado por canal por separado.

| Verificación disponible | Alcance |
| --- | --- |
| Suite predeterminada | H2 en memoria y simulación: destinatarios, estados, reintentos, firma de webhook, filtros de acceso y adaptadores con respuestas controladas. |
| Paso PostgreSQL de CI | `CI_POSTGRES=true`, migraciones Flyway V1–V4 y contratos de persistencia mediante `PostgresMigrationContractTest`. H2 no sustituye esta comprobación. |
| Restauración aislada de CI | `scripts/verify-postgres-restore.sh` comprueba backup/restauración en la base efímera del workflow. |
| Empaquetado | JAR y preparación de imagen; una imagen construida no acredita un despliegue. |

## Pendientes y evidencia de entrega

- Completar la separación de reglas, persistencia y transporte prevista para la evolución Clean.
- Validar autorización, remitentes, plantillas, cuotas y entrega de cada proveedor con destinatarios autorizados. Conservar evidencia saneada del intento y del evento correspondiente.
- Verificar cada entorno publicado contra su SHA y digest, sus migraciones y el acceso interno. La preparación de Azure y los workflows de imagen no acreditan aprovisionamiento ni publicación nuevos.
- Consultar los resultados de CI del HEAD que se vaya a integrar. Los comandos y pruebas descritos aquí son procedimientos y contratos existentes; una modificación de este README no constituye una nueva ejecución ni una nueva entrega por canal.

## Ecosistema y ramas

| Componente | Repositorio |
| --- | --- |
| API REST | [gymvip-backend](https://github.com/gymvip-upeu/gymvip-backend/tree/develop) |
| Portal | [gymvip-frontend](https://github.com/gymvip-upeu/gymvip-frontend/tree/develop) |
| App móvil | [gymvip-mobile](https://github.com/gymvip-upeu/gymvip-mobile/tree/develop) |
| Comunicaciones | [gymvip-ms-comunicaciones](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/develop) |
| Web pública | [gymvip-publico](https://github.com/gymvip-upeu/gymvip-Landing-Page/tree/develop) |

Este README corresponde a `Desarrollo-de-gym-multiempresa`. Los cambios se revisan por PR hacia `develop`. Para una entrega, consulta CI del mismo SHA y evidencia del entorno. En el espacio de trabajo integrado, `../documentos/` contiene las reglas, API, arquitectura, pruebas e historial.


## Estado V7 · 08/12/2026

Microservicio Spring Boot3.5.16/Java21 de canales WhatsApp/Resend, integración interna con backend y adaptadores/persistencia separados. Sin cambios funcionales nuevos V7 en este corte. CI del HEAD publicado974b776 aprobado; esto no acredita entrega real de mensajes ni validación de cambios de otros repositorios.

Trabajo en `Desarrollo-de-gym-multiempresa`; aceptación/publicación por incrementos y CI del SHA exacto. Sin cobros reales ni nuevos recursos cloud; piloto con límiteUS$25/mes. Véanse los documentos centralizados `../documentos/GYMVIP_V7_ESTADO_INICIAL.md` y `../documentos/GYM-VIP-V7/PLAN_VALIDACION_CIERRE_V7.md` para evidencias y pendientes. No se modificó main o develop en este corte.

Validación local V7 adicional:13 pruebas de EmailSender/WhatsAppService/Recipient aprobadas con adaptadores simulados y H2, sin envíos reales.


## V7 · validación local y publicación por PR

La campaña completa del backend terminó el 08/12/2026 a las 17:05:36 (Lima): 1.235 pruebas, 0 fallos, 0 errores, 1 omisión de enlace simbólico Windows. PostgreSQL 18.7 temporal solo en loopback, esquema sintético recreado, Flyway hasta V85; apagado confirmado. No valida despliegue, pagos reales, emisión fiscal ni entrega FCM.

Corregidos el conflicto entre cancelación Orders y retención de revisión, el contrato DTO de candidatos, permisos de escrituras operativas y fixtures de integración (actores explícitos, caja sandbox, turnos compatibles, preservación de recibos inmutables). UNKNOWN nunca se convierte en pago. Las revisiones independientes cubren áreas específicas; no equivalen a auditoría exhaustiva de todas las funciones acumuladas.

Web: 356 casos, 355 aprobados y 1 omisión Windows, lint/build/arquitectura y 18 escenarios de permisos 390/1440 aprobados. Móvil: 255 pruebas en escritorio y en cada variante Android Debug/Release, sin fallos; no son 765 casos únicos. Comunicaciones: 13 pruebas simuladas aprobadas, sin envío real. La APK pública continúa siendo 1.1.18 build 20, anterior a estos cambios V7; no se publica una APK nueva en este corte.

Los cambios se preparan en Desarrollo-de-gym-multiempresa hacia develop mediante PR borrador. No se fusiona ni despliega este incremento sin CI del HEAD exacto y autorización correspondiente. Cobros reales desactivados, sin recursos/SKU/escala nuevos; límite US$25/mes conservado sin certificación nueva del gasto real. Fases V7 abiertas según la matriz de aceptación, no se asigna porcentaje inventado.
