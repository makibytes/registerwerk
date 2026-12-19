---
title: 5a. Operativa de repo
description: Negociar y gestionar compraventas con pacto de recompra bilaterales mediante RFQ dirigidas o abiertas.
---

# Etapa 5a — Operativa de repo

Un **acuerdo de recompra (repo)** son dos operaciones vinculadas pactadas a la vez: una parte vende valores a cambio de efectivo en la fecha de inicio y se compromete a recomprar valores equivalentes por un importe fijo en la fecha final. La diferencia de efectivo es el rendimiento del repo.

El Repo Desk de Registerwerk modela ese flujo bilateral. Está deliberadamente separado de los [préstamos garantizados con valores](repo-lending.md), en los que el prestatario pignora la garantía en un fondo aislado en la cadena y la deuda se devenga de forma continua.

| | Repo Desk | Préstamo garantizado con valores |
|---|---|---|
| Contraparte | Empresas concretas, bilateral | Mercado agrupado |
| Forma jurídica/económica | Venta con recompra pactada | Préstamo con garantía |
| Precio | Cotización y precio de recompra fijos | Tipo variable según la utilización |
| Plazo | Fecha de inicio y de fin | Abierto hasta el reembolso o la liquidación |
| Gestión del riesgo | Recorte, llamadas de margen, sustitución | LTV, oráculo, liquidación automática |
| Liquidación de la operación | Ambas empresas confirman cada tramo | Transacciones de cartera contra un contrato |

## 1. Enviar la RFQ

Abra **Trader → Repo Desk → New RFQ** e introduzca:

- si quiere **tomar efectivo prestado** o **prestar efectivo**;
- el valor en garantía y la cantidad;
- el principal en efectivo y la divisa;
- la fecha de inicio, la fecha final, el tipo anual de repo orientativo y el recorte;
- liquidación DvP o FoP; y
- un vencimiento de la RFQ anterior a la fecha de inicio.

Use una **RFQ dirigida** para un grupo de intermediarios seleccionado. Solo esas empresas pueden verla y cotizarla. Use una **RFQ abierta** (broadcast) para buscar precio entre todos los operadores admitidos.

!!! warning "La difusión no es anónima"
    Las empresas admitidas ven quién solicita y las condiciones pedidas. Las cotizaciones son privadas, la RFQ no. Use la distribución dirigida para necesidades de financiación sensibles.

## 2. Comparar cotizaciones privadas

Cada intermediario invitado puede mantener una cotización activa y sustituirla hasta el vencimiento. Una sustitución es una **nueva versión de la cotización**: la versión anterior pasa a `SUPERSEDED` y ya no puede aceptarse. Los intermediarios no ven las condiciones de la competencia. Quien solicita ve a la vez el efectivo, el tipo anual, el recorte, la validez y el mensaje, de modo que puede comparar el conjunto económico y no solo el tipo.

Aceptar una cotización rechaza las alternativas y fija una operación. La solicitud de aceptación lleva el `termsHash` que el servidor mostró para esa versión; si la cotización se sustituyó o cambió entretanto, la aceptación se rechaza (409) y debe revisar las condiciones actuales. Las condiciones aceptadas se guardan en la operación y no cambian después. El sistema calcula:

```text
repurchase amount = cash principal + round(cash principal × annual rate × term days / (basis × 100))
```

(Importe de recompra = principal + rendimiento redondeado de principal × tipo anual × días de plazo / (base × 100).) La base de cómputo de días es 360 (ACT/360) por defecto y 365 para las divisas que usan habitualmente ACT/365 (por ejemplo, GBP); los intereses y los importes se redondean a la unidad menor de la divisa.

La interfaz expresa el tipo anual en porcentaje: 3,25 significa 3,25 %, no 0,0325 %.

## 3. Liquidar los tramos de apertura

```mermaid
sequenceDiagram
    participant L as Prestamista de efectivo
    participant D as Repo Desk
    participant B as Prestatario de efectivo
    L->>B: Principal en efectivo
    B->>D: Confirmar efectivo recibido + referencia
    B->>L: Valores en garantía
    L->>D: Confirmar garantía recibida + referencia
    D-->>L: Operación OPEN
    D-->>B: Operación OPEN
```

La plataforma no deduce la recepción de una referencia de transacción tecleada. Cada **receptor** confirma el tramo que ha recibido. La operación solo pasa a `OPEN` tras las dos confirmaciones. DvP sigue siendo el método preferido porque reduce el riesgo de principal; elegir FoP es una excepción operativa explícita, no un atajo.

## 4. Gestionar el plazo

- Cada tramo tiene un **pagador**, que lo declara enviado (con una referencia), y un **receptor**, que lo confirma o lo disputa.
- El prestamista de efectivo puede emitir una **llamada de margen** respaldada por una referencia de valoración y un importe; el importe no puede superar el déficit que implica esa valoración, y el prestatario dispone al menos del plazo de subsanación configurado (24 horas por defecto). El prestatario declara entregado el complemento; **solo la confirmación del prestamista cancela la llamada**.
- El prestatario puede pedir una **sustitución de la garantía** (un registro de solicitud aparte). Si el prestamista la aprueba, deben confirmarse ambos tramos (prestamista: sustituta recibida; prestatario: original devuelta) antes de que cambie la garantía. No hay sustitución en operaciones cerradas, incumplidas o en disputa, y la sustituta debe superar las mismas comprobaciones de vencimiento y de tenencia.
- **El incumplimiento es un proceso en dos pasos.** El acreedor de una obligación vencida notifica un *aviso de incumplimiento*; tras el periodo de gracia (24 horas por defecto) puede declararse el incumplimiento, pero solo si la obligación sigue sin cumplirse y la contraparte no ha declarado haber cumplido. Si el prestatario pagó y el prestamista lo confirmó, pero nunca devolvió la garantía, el *prestatario* puede declarar el incumplimiento (la parte incumplidora es entonces el prestamista). El prestamista no puede declarar incumplido a un prestatario que ha pagado.
- Cualquiera de las partes puede abrir una **disputa**; la operación se congela (sin incumplimiento, cierre, llamada de margen ni sustitución) hasta que el operador registre un resultado con una base jurídica y un segundo aprobador. El operador no resuelve el fondo. Las partes pueden añadir notas de prueba en cualquier momento.
- Cada acción se añade al ciclo de vida compartido con la empresa, la hora, el importe o la referencia y una nota.

### Admisión, tenencias y garantía

- Ambas empresas deben haberse **adherido** al Repo Desk (administrador de la empresa), ser cliente profesional o contraparte elegible y superar el control de KYC/sanciones. El directorio solo muestra las empresas adheridas e inscritas (nombre y LEI); el selector de garantía solo muestra los valores que realmente posee.
- Las llamadas de margen, los avisos y las declaraciones de incumplimiento protegen una exposición existente, así que al acreedor solo se le rechaza ante un **bloqueo firme**: la empresa no está activa o tiene un resultado de sanciones sin resolver. Un KYC caducado o un Sperrvermerk en cualquier cartera no desarma al prestamista: la medida sigue adelante, la operación se marca (`PARTY_FLAGGED`) y el operador del registro recibe una tarea. Las exposiciones nuevas, las sustituciones y su aprobación mantienen el control completo.
- El prestatario de efectivo debe tener en el registro las unidades en garantía y estas no deben estar gravadas: las unidades pignoradas en otro repo abierto, o anunciadas o reservadas en la negociación secundaria, no pueden pignorarse de nuevo, y las pignoradas no pueden anunciarse ni venderse. Es un gravamen interno; no se practica ninguna inscripción registral (Sperrvermerk).
- El repo debe terminar **antes** del vencimiento (o de la amortización o el reembolso pendientes) de la garantía, y el activo en garantía no puede reembolsarse mientras un repo abierto lo use. Las operaciones societarias sobre la garantía durante el plazo se anotan en la operación y se notifican a ambas partes; cualquier pago compensatorio lo liquidan las partes según su acuerdo.
- Ambas empresas necesitan un **LEI** válido. Cada operación recibe un UTI y expone los campos SFTR que Registerwerk conserva (`GET /api/v1/repo-desk/trades/{id}/sftr-fields`). Registerwerk no declara conforme a SFTR; las partes siguen siendo responsables. La liquidación es bilateral y autoconfirmada: no hay un mecanismo atómico de entrega contra pago.

Estos controles dejan constancia del flujo. No sustituyen el contrato marco de las partes, la lista de garantías admisibles, el agente de valoración, el acuerdo de custodia, el procedimiento de disputa ni el dictamen de compensación por liquidación anticipada que sea aplicable.

## 5. Cerrar

En la fecha final, cualquiera de las partes inicia la liquidación de cierre. El prestamista de efectivo confirma la recepción del importe de recompra fijo; el prestatario confirma la devolución de la garantía. Solo ambas confirmaciones cierran la operación.

!!! info "Lo que demuestra la demo"
    La demo demuestra la confidencialidad de la RFQ, el cálculo del plazo, las transiciones de estado y un registro operativo compartido. No afirma exigibilidad jurídica, firmeza de la liquidación en sistemas externos, tratamiento contable, reconocimiento de capital regulatorio ni compensación exigible por liquidación anticipada.

[Etapa 5b: Préstamos garantizados con valores :octicons-arrow-right-24:](repo-lending.md){ .md-button .md-button--primary }
