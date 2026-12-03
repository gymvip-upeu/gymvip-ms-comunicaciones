# GYM VIP · Microservicio de comunicaciones

Servicio Spring Boot que separa los canales de mensajería del núcleo de gestión. La revisión actual de `develop` añade adaptadores y trazabilidad de intentos. La aceptación por un proveedor se registra por separado de la entrega al dispositivo.

## Alcance de `main`

El código de esta rama es el prototipo de simulación: Spring Boot 3.4.3, Java 21, controlador HTTP y puertos para correo y WhatsApp, con adaptadores en memoria/consola. Las integraciones y la configuración del servicio vigente se consultan en la rama de integración.

## Probar el prototipo de esta rama

Con Java 21 y Maven instalado, ejecuta `mvn test` o `mvn spring-boot:run`. Consulta `src/main/resources/application.yml` para el puerto y los perfiles. Usa datos sintéticos para las solicitudes de demostración.

## Código y documentación vigentes

- [Rama de integración `develop`](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/develop)
- [Rama de revisión `Desarrollo-de-gym-multiempresa`](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/Desarrollo-de-gym-multiempresa)

## Repositorios del ecosistema

- [API](https://github.com/gymvip-upeu/gymvip-backend/tree/develop)
- [Portal](https://github.com/gymvip-upeu/gymvip-frontend/tree/develop)
- [Aplicación móvil](https://github.com/gymvip-upeu/gymvip-mobile/tree/develop)
- [Comunicaciones](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/develop)
- [Landing](https://github.com/gymvip-upeu/gymvip-Landing-Page/tree/develop)
