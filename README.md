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

Java 21 y Spring Boot 3.5.16, declarados en `pom.xml`. `api/` agrupa endpoints, `domain/` integra hoy reglas, orquestación y contratos de persistencia, e `infrastructure/` contiene adaptadores y protección de transporte. El código actual conserva dependencias de Spring/JPA en el dominio. La separación Clean completa forma parte de la fase de evolución.

## Probar

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
```

Consulta `src/main/resources/application.yml` y `application-mailpit-demo.yml` para perfiles y parámetros. Configura `COMMS_MODE`, la autenticación entre servicios y credenciales de proveedores por el mecanismo privado del entorno. Separa perfiles de prueba y entrega externa. La suscripción del proveedor, CORS, secreto de firma y cuotas se validan en su entorno autorizado. Los logs de pruebas solo usan destinatarios sintéticos.

La integración con Azure está en las plantillas del backend y los operadores de imagen del microservicio. Verifica el digest, el estado del servicio interno y el resultado por canal por separado.

## Ecosistema y ramas

| Componente | Repositorio |
| --- | --- |
| API REST | [gymvip-backend](https://github.com/gymvip-upeu/gymvip-backend/tree/develop) |
| Portal | [gymvip-frontend](https://github.com/gymvip-upeu/gymvip-frontend/tree/develop) |
| App móvil | [gymvip-mobile](https://github.com/gymvip-upeu/gymvip-mobile/tree/develop) |
| Comunicaciones | [gymvip-ms-comunicaciones](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/develop) |
| Web pública | [gymvip-publico](https://github.com/gymvip-upeu/gymvip-Landing-Page/tree/develop) |

Este README corresponde a `Desarrollo-de-gym-multiempresa`. Los cambios se revisan por PR hacia `develop`. Para una entrega, consulta CI del mismo SHA y evidencia del entorno. En el espacio de trabajo integrado, `../documentos/` contiene las reglas, API, arquitectura, pruebas e historial.
