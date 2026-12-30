# Continuidad · GYMVIP · Comunicaciones

**Corte documental:** 28 de diciembre de 2026. **Estado general:** Candidato de entrega.

Microservicio Java/Spring de plantillas, vistas previas, historial y reintentos de comunicaciones.

## Punto de partida

- **Carpeta principal.** `Desarrollo-de-gym-multiempresa` en `8cab11d`, un commit por delante del upstream local registrado y `graphify-out/` sin seguimiento.
- **Base con el avance citado.** `codex-worktrees/gymvip-comms-phase2` → `codex/gymvip-comms-fase-v` en `8a5744c`.
- Las referencias Git son las observadas localmente al preparar esta entrega. Las pruebas corresponden al commit y al ambiente indicados en los informes.

## Estado por frente

| Estado | Frente | Trabajo realizado y evidencia |
| --- | --- | --- |
| Completado en QA | Vista previa e historial | `40d88b6` valida parámetros y límites al renderizar. `2247201` ordena por fecha e ID para paginación estable. Fase IV registró 18 pruebas y luego 6/6 para paginación. |
| Completado en QA | Reintentos e idempotencia | `8a5744c` retira contenido reintentable de fallos definitivos, conserva el de fallos temporales y sanea errores persistibles. 30 pruebas y JAR. |
| Completado en QA | Puente API | El candidato emparejado con el backend `909000d` mantiene un intento y aislamiento de empresa en una prueba distribuida con proveedor simulado. |
| En inicio | Aceptación con proveedor autorizado | Quedan confirmaciones de entrega, operaciones y fallas observables con un proveedor real autorizado. |

## Roadmap para retomar

1. **P0.** Ejecutar el JAR candidato con H2 y proveedor simulado junto a backend `909000d`. Repetir autorización, cortes, reintento definitivo/temporal e historial por empresa.
2. **P1.** Validar credenciales y proveedor exclusivamente en un ambiente autorizado, con destinatarios de prueba y observabilidad.
3. **P1.** Revisar los commits de idempotencia y paginación antes de integrar al checkout oficial.

## Verificación y referencias

`codex-worktrees/evidence/gymvip/comms-fase-v-reintentos.log` y `bridge-fase-v-runner.log`. Ver el [backend](../gymvip-backend/CONTINUIDAD.md).

- [Dossier de entrega del 27 de diciembre](../../../AcostaDev-Auditoria/2026-12-23/ACOSTADEV_HANDOVER_2026-12-27/04_GYMVIP.md)
- [Fase V de Codex](../../codex-worktrees/RESULTADO_CODEX_FASE_V_DESARROLLO_FUNCIONAL_28D.md) · [Backlog con criterios de aceptación](../../codex-worktrees/CODEX_BACKLOG_VIVO.md) · [Índice de continuidad](../../CONTINUIDAD_PROYECTOS.md)

**Escala.** No iniciado = trabajo pendiente sin implementación registrada. En inicio = análisis, diseño o prototipo. En desarrollo = implementación parcial. Desarrollo avanzado = funciones principales implementadas con pruebas focalizadas. En validación / candidato de entrega = revisión identificada con evidencia y aceptación pendiente. Completado = alcance descrito con criterio de cierre aprobado. Bloqueado señala una dependencia concreta.
