---
title: DORA — Gestión de riesgos de TIC
description: Prototipo ICT de registros de incidentes, pruebas de resiliencia y proveedores externos; no es una implementación completa de DORA.
---

# DORA — Ley de resiliencia operativa digital { #dora-digital-operational-resilience-act }

!!! warning "EXTERNAL_REVIEW_REQUIRED"
    Esta página registra las asignaciones de control previstas y el comportamiento actual del repositorio. No es asesoramiento legal
    ni evidencia de que DORA se aplica a un operador en particular, de que existe un marco de control DORA completo, o de que un incidente ha sido clasificado o reportado válidamente. La aplicabilidad, la clasificación,
    los plazos, las autoridades competentes, los formularios, los canales y las pruebas requieren una revisión actual específica del operador, el servicio, el incidente, la jurisdicción y la implementación,
    por parte de un abogado calificado y de los propietarios responsables de resiliencia y cumplimiento.

El repositorio contiene un registro operativo manual para incidentes de TIC, pruebas de resiliencia y proveedores externos.
No es una implementación de informes a la autoridad.

## Alcance y aplicabilidad { #scope-and-applicability }

La aplicabilidad de DORA no se puede inferir del nombre del repositorio, un valor de jurisdicción `eWpG`, un estándar de token
o la presencia de un módulo `dora`. Las capacidades reguladas del operador y los servicios
realmente realizados deben clasificarse externamente antes de depender de cualquier mapeo de control.

Las declaraciones de la legislación vigente sobre los artículos DORA, las normas técnicas, los umbrales de clasificación y los plazos de presentación de informes
deben verificarse frente a las fuentes oficiales actuales como parte de esa revisión.

## Registro de incidentes actual { #current-incident-record }

Un operador autorizado puede crear manualmente un `IctIncident` a través de
`POST /api/v1/dora/incidents`. La entidad actual registra:

- categoría: `DATA_BREACH`, `SYSTEM_OUTAGE`, `RANSOMWARE`, `THIRD_PARTY_FAILURE` o `OTHER`;
- gravedad: `LOW`, `MEDIUM`, `HIGH` o `MAJOR`;
- estado: `DETECTED`, `INVESTIGATING`, `CONTAINED`, `RESOLVED`,
  `REPORTED_TO_AUTHORITY` o `CLOSED`;
- descripción, etiquetas de eventos de origen, marcas de tiempo, causa raíz, solución, asignación y una referencia de autoridad introducida por el operador;
- marcas de tiempo de recordatorio calculadas por la aplicación para incidentes registrados como `MAJOR`.

Estos valores son datos operativos introducidos por el operador. Un estado como `REPORTED_TO_AUTHORITY`, o un `authorityRef`, registra una afirmación del operador; la aplicación no verifica de forma independiente un acuse de recibo o una aceptación por parte de la autoridad.

## Monitoreo de fechas límite { #deadline-monitoring }

`DoraService` ejecuta un trabajo diario que consulta las fechas límite de las solicitudes vencidas y escribe mensajes de registro.
También expone indicadores para registros vencidos. El trabajo no envía una notificación, no genera un informe
con formato de autoridad, no demuestra que la fecha límite configurada sea legalmente correcta, ni notifica a todo el personal responsable.

El modelo actual no representa un flujo de trabajo completo de informes inicial/intermedio/final.
Los operadores no deben utilizar sus marcas de tiempo como plazos legales sin una revisión legal y regulatoria vigente.

## Detección automática de incidentes — no implementada { #automatic-incident-detection-not-implemented }

Los eventos de auditoría interna, deriva de cadena, indexador, RPC o filtrado no se clasifican automáticamente
y se convierten en registros `IctIncident`. `sourceEventType` y `sourceEventRef` son campos de correlación proporcionados manualmente,
no evidencia de una canalización de detección automatizada.

## Registros de terceros de TIC { #ict-third-party-records }

La entidad `ThirdPartyProvider` almacena campos operativos que incluyen nombre, categoría, criticidad,
LEI, país, fechas de contrato, notas de subcontratación, contacto, SLA, RTO/RPO y un indicador de notificación mantenido por el operador.
Los registros se enumeran a través de:

- `GET /api/v1/dora/providers`
- `GET /api/v1/dora/providers/expiring`

Esta tabla no es un registro de información DORA completo ni aprobado por la autoridad. No se implementa ninguna
exportación del Art. 28 lista para la autoridad y validada por esquema.

## Registros de pruebas de resiliencia { #resilience-test-records }

El módulo puede registrar y enumerar metadatos de pruebas de resiliencia y resaltar registros cuya próxima fecha de vencimiento configurada
ha pasado. No ejecuta una prueba de resiliencia, no valida su evidencia, no establece el alcance de
TLPT ni certifica el resultado.

## Enrutamiento y presentación ante la autoridad — no implementado { #authority-routing-and-filing-not-implemented }

El repositorio no implementa el enrutamiento de autoridad DORA específico de la jurisdicción, formularios o esquemas oficiales,
transmisión autenticada, recibos de entrega, correcciones, gestión de rechazos ni aceptación por parte de la autoridad. Registrar
que se reportó un incidente no constituye evidencia de presentación.

## Controles criptográficos y claves { #cryptographic-controls-and-keys }

La norma de gestión de riesgos de DORA (Reglamento Delegado (UE) 2024/1774, artículos 6 y 7) exige una política sobre cifrado y controles criptográficos, que incluya actualizar la tecnología según evolucione el criptoanálisis, y la gestión de las claves criptográficas a lo largo de su ciclo de vida. El repositorio ofrece material de ingeniería al que un operador puede recurrir para ello. No es la política del operador, y nada de esto se ha evaluado frente a esos artículos.

| Tema | Material |
|---|---|
| Qué está protegido con qué algoritmo y qué no | [Criptografía poscuántica](../platform/post-quantum.md), el [inventario y CBOM](crypto-inventory.md) generados |
| Cambiar o desactivar un algoritmo | [Criptoagilidad](../platform/crypto-agility.md) |
| Ciclo de vida y rotación de claves | [Rotación de claves y secretos](../platform/crypto-agility.md#rotating-keys-and-secrets) |
| Reacción ante un algoritmo roto | [Guía de actuación](../operator/security/algorithm-break-playbook.md) |

## Controles de incidentes (fase 6)

- **Momento de conocimiento**: `awarenessAt` se introduce al crear (por defecto ahora, nunca en el futuro) y es inmutable; los plazos de 24 h y un mes corren desde él.
- **Clasificación**: `POST /api/v1/dora/incidents/{id}/classify` (step-up, motivo obligatorio, criterios opcionales) clasifica o reclasifica; escalar a `MAJOR` inicia el plazo de 4 h y recalcula todos los plazos. Retirar `MAJOR` requiere un segundo aprobador y deja una marca de degradación. Quién clasifica es una decisión abierta del operador.
- **Plazos**: notificación inicial 4 h tras la clasificación / 24 h desde el conocimiento (el menor), informe intermedio 72 h después de la notificación inicial, informe final 30 días desde el conocimiento (conservador). La supervisión se ejecuta cada 15 minutos hasta el informe final, con independencia del estado; los incumplimientos se avisan por correo a los administradores del registro.
- **Informes**: filas solo de adición (`INITIAL`, `INTERMEDIATE`, `FINAL`) con referencia de la autoridad; las primeras marcas de tiempo y la referencia no se pueden sobrescribir. `REPORTED_TO_AUTHORITY` solo se establece al registrar el informe final. Cerrar un incidente `MAJOR` exige pruebas de los informes inicial y final y un segundo aprobador.
- **Borradores automáticos**: una escritura de auditoría fallida de forma permanente abre un borrador sin clasificar que una persona debe clasificar.
- Las exportaciones CSV etiquetan correctamente los plazos y neutralizan las fórmulas de hoja de cálculo en celdas de texto.
