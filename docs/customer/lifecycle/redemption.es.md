---
title: 6. Operaciones societarias y amortización
description: Cupones, fechas de registro, extractos de rendimientos — y cómo un valor se amortiza finalmente y se destruye.
---

# Etapa 6 — Operaciones societarias y amortización

*Pasan cinco años. Dos veces al año Nordwind paga intereses. Después el préstamo termina.*

Una **operación societaria** es todo lo que hace el emisor y que afecta a los titulares en cuanto titulares. Pagar un cupón. Pagar un dividendo. Desdoblar los títulos. Convertirlos. Devolver el principal. El término es antiguo y algo engañoso — nada de esto exige que una sociedad haga algo inusual. Es sencillamente la categoría de los *acontecimientos que el registro debe reflejar*.

---

## El problema que toda operación societaria debe resolver

El bono cambia de manos constantemente. Los cupones se pagan dos veces al año. Por tanto:

**¿A quién se paga?**

La respuesta no puede ser «a quien lo tenga cuando llegue el pago» — eso no se puede saber por anticipado y haría caótica la negociación. Los mercados lo resuelven con tres fechas, y vale la pena aprenderlas una vez, porque toda operación societaria en todo mercado las utiliza.

| Fecha | Qué significa |
|---|---|
| **Fecha de anuncio** | El emisor declara la operación. Todavía no ocurre nada. |
| **Fecha de registro** | Se fotografía el registro. **Quien sea titular en ese instante cobra** — pase lo que pase después. |
| **Fecha ex-cupón** | A partir de aquí el valor se negocia *sin* el pago pendiente. Quien compre después no tiene derecho a él. |
| **Fecha de pago** | El dinero se mueve efectivamente. |

!!! example "El tercer cupón de Nordwind"

    | | |
    |---|---|
    | Anunciado | 1 de mayo |
    | Fecha ex-cupón | 12 de junio |
    | **Fecha de registro** | **15 de junio** |
    | Fecha de pago | 30 de junio |

    Un inversor que el 15 de junio tenga 100 títulos recibe 2.250 € el 30 de junio — 100.000 € nominales × 4,5 % ÷ 2.

    Si vende el 20 de junio, cobra **igualmente** el pago: era titular en la fecha de registro. El comprador lo sabe — por eso el precio baja aproximadamente el importe del cupón en la fecha ex-cupón. No se ha perdido nada; el derecho simplemente se quedó con el vendedor.

??? note "Para especialistas: la fotografía es una tabla real"

    La instantánea de la fecha de registro se materializa como una fila por titular, y recoge el titular, la dirección de monedero, el nominal mantenido en ese instante y el derecho calculado.

    Dos razones para almacenarla en lugar de recalcularla. Primera, el derecho debe ser reproducible años después, y un recálculo a partir de un registro mutable no lo sería. Segunda, el identificador del inversor se desnormaliza en cada fila, de modo que «rendimientos totales de este inversor en el ejercicio N» se responda sin un join entre módulos — justo la consulta que necesita un certificado fiscal.

---

## El ciclo de vida de una operación societaria

```mermaid
stateDiagram-v2
    direction LR
    [*] --> PROPOSED: propuesta por el emisor
    [*] --> ANNOUNCED: creada por el sistema
    PROPOSED --> ANNOUNCED: el operador aprueba
    PROPOSED --> REJECTED: el operador rechaza
    ANNOUNCED --> RECORD_DATE_SET
    RECORD_DATE_SET --> COMPUTED: instantánea tomada
    COMPUTED --> AWAITING_SETTLEMENT: emisor certifica + operador confirma
    AWAITING_SETTLEMENT --> SETTLED: pagada
    SETTLED --> CLOSED
    ANNOUNCED --> CANCELLED
    RECORD_DATE_SET --> CANCELLED
    COMPUTED --> CANCELLED
```

Los cupones y las amortizaciones se **crean por el sistema** — generados automáticamente a partir del calendario de pagos o de la fecha de vencimiento, en lugar de confiarse a la memoria de alguien, y comienzan en `ANNOUNCED`. Los dividendos, los desdoblamientos y las amortizaciones anticipadas son **propuestos por el emisor**: el emisor presenta una operación que comienza en `PROPOSED`, y solo se incorpora al registro (`ANNOUNCED`) una vez que un operador la ha revisado y aprobado — o se descarta de forma definitiva (`REJECTED`) si no.

El paso `COMPUTED` → `AWAITING_SETTLEMENT` exige la conformidad de **dos partes separadas**, sea cual sea el origen de la operación: el emisor certifica que la obligación subyacente está realmente lista — el efectivo de un cupón o dividendo, el mecanismo de un desdoblamiento o una amortización anticipada — y después un operador confirma el lado del registro/on-chain. El error catastrófico más común en la administración de valores es pagar a la lista equivocada, y que deban conformarse dos organizaciones, no dos compañeros de la misma, hace mucho más difícil que eso ocurra sin ser detectado. La certificación del emisor es una acción autenticada normal; solo la confirmación del operador exige [verificación reforzada](../../compliance/step-up-mfa.md). Si el emisor nunca certifica, un operador puede anular el requisito — quedando registrado como una excepción distinta y permanentemente visible, nunca indistinguible de una certificación genuina.

### Los tipos que modela Registerwerk

Solo un subconjunto puede crearse hoy realmente — el resto está modelado (tiene un lugar en el ciclo de vida y en la mecánica de liquidación) pero aún no tiene una vía de creación.

**Compatible hoy**

| | Creada por |
|---|---|
| `COUPON`, `INTEREST_PAYMENT` | El sistema, a partir del calendario de pagos. |
| `REDEMPTION` | El sistema, en la fecha de vencimiento. |
| `DIVIDEND` | Propuesta del emisor, revisada por el operador. |
| `SPLIT` | Propuesta del emisor, revisada por el operador. Se liquida mediante la constatación manual del operador — ningún estándar de token compatible dispone de una primitiva de desdoblamiento on-chain. |
| `CALL` | Propuesta del emisor, revisada por el operador. Amortización anticipada por el emisor, cuando las condiciones lo permiten. |
| `PARTIAL_REDEMPTION` | Propuesta del operador, aprobada por un segundo administrador del registro. Devuelve parte del nominal ([amortización parcial](#partial-redemption)). |

**Modelado, aún no compatible**

| | |
|---|---|
| `REVERSE_SPLIT` | Reducir el número de títulos sin cambiar el valor total. |
| `CONVERSION` | Transformar el instrumento en otro. |
| `CAPITAL_CALL` | Requerir desembolsos adicionales a los titulares. |

### Amortización parcial { #partial-redemption }

El emisor devuelve parte del principal y el resto sigue vivo. El registro la propone en las operaciones societarias del activo, con una fecha de pago y un importe por unidad, y un segundo administrador del registro la aprueba. A partir de ahí sigue los mismos pasos que cualquier pago: record date, derechos calculados, certificación del emisor y confirmación del operador.

Una vez liquidada, el nominal de cada unidad es menor. No se queman unidades y el bono sigue activo. El cupón que se paga ese día todavía se calcula sobre el nominal anterior; los cupones posteriores, la amortización al vencimiento, una amortización anticipada y el extracto del registro usan el nominal que aún se debe por unidad.

- La fecha de pago es una fecha de cupón anterior al vencimiento, para no partir ningún periodo de interés. Un bono sin cupones no puede amortizarse parcialmente.
- El importe es inferior al nominal que aún se debe por unidad, y no puede haber otra amortización abierta.
- Se rechaza mientras haya órdenes de suscripción abiertas. Hasta que se liquide no se admiten órdenes nuevas, y los cupones posteriores y la amortización al vencimiento esperan.
- Los bonos de Canton quedan excluidos: su instrumento en el ledger fija el valor nominal.

---

## Extracto de rendimientos (no es un certificado fiscal) { #tax-certificates }

Para los titulares alemanes, los rendimientos de un valor tributan. Registerwerk ofrece cada año un **Ertragsübersicht** (extracto de rendimientos) con lo abonado al titular en un año determinado, pero **no es una Steuerbescheinigung** en el sentido del § 45a EStG.

Se genera a partir de las filas de operaciones societarias liquidadas: para cada inversor, los derechos de cupón, intereses y dividendos del año natural, agrupados **por divisa** (nunca se suman importes de divisas distintas). Las devoluciones de principal (amortización, llamada, amortización parcial) y los desembolsos exigidos **no son rendimientos** y se excluyen; las ganancias por transmisión o amortización no se determinan, porque el registro no conserva los costes de adquisición.

!!! warning "Acredita lo que se pagó, no lo que se debe"
    El extracto es una constancia fáctica de los repartos brutos procedentes de este registro. No es asesoramiento fiscal, no tiene en cuenta rendimientos obtenidos en otros sitios y no calcula la deuda tributaria de nadie. **Registerwerk no retiene Kapitalertragsteuer ni Solidaritätszuschlag**: los cupones se pagan en bruto y el extracto lo indica (retenido: 0,00). Si el registrador actúa como agente de pagos que retiene y certifica es una decisión de fondo aún abierta; hasta entonces, titulares y emisores siguen siendo responsables de la retención y la declaración.

---

## La amortización — el final

Al vencimiento el préstamo termina. Nordwind devuelve 1.000 € por título a quienes los tengan en la fecha de registro, y los títulos dejan de existir.

Mecánicamente se trata de una operación societaria de tipo `REDEMPTION`, generada automáticamente al llegar la fecha de vencimiento, exactamente igual que los cupones. La diferencia está en lo que ocurre después:

1. Se toma la instantánea de la fecha de registro.
2. El derecho de cada titular es su nominal al valor nominal.
3. El emisor certifica, un operador confirma, y el pago se liquida.
4. Los tokens se **destruyen** — eliminados on-chain, la oferta vuelve a cero.
5. El activo pasa a `REDEEMED`.

```mermaid
stateDiagram-v2
    direction LR
    ISSUED --> REDEEMED: amortizar
    SUSPENDED --> REDEEMED: amortizar
    REDEEMED --> [*]
```

`REDEEMED` es terminal. No existe transición de salida — ni reactivación ni reemisión. Un valor amortizado está cerrado, y el registro conserva su historial completo de forma permanente.

!!! danger "La destrucción es irreversible, y está vigilada"
    Destruir tokens es una operación tan afilada como crearlos. Una destrucción forzosa al amparo del §26 eWpG exige [autenticación reforzada](../../compliance/step-up-mfa.md), queda anotada en el registro de auditoría con la persona que la realizó y, en algunas configuraciones, requiere doble control.

    Fíjese en lo que la amortización **no** hace: no borra nada. Las filas de titulares se marcan como eliminadas, nunca se suprimen, porque un asiento registral del §16 eWpG que desapareciera no podría satisfacer las obligaciones de conservación e inalterabilidad. Todo sigue siendo consultable — simplemente queda marcado como cerrado.

### Cuando la amortización no se produce

La fecha de pago pasa y nada se liquida. La plataforma no lo llama impago de inmediato: el pago aparece primero como **pago pendiente** (vencido) mientras corre el plazo de gracia — por defecto 30 días para intereses y 7 días para principal. Solo si sigue sin liquidarse después, el cupón se marca como **perdido** y el bono como **en impago**. Si el pago se liquida en cualquier momento, la marca se borra y el bono se marca como reembolsado (o el cupón como pagado).

Registerwerk levanta la bandera. No puede exigir un crédito — eso corresponde al comisario del sindicato, a los titulares y a los tribunales.

---

## Toda la historia en seis líneas

1. **Diseño** — Nordwind describe un bono; el operador lo aprueba.
2. **Emisión** — se despliega un contrato, se admite a los inversores, se acuñan 50.000 títulos.
3. **Tenencia** — los inversores mantienen; el registro es la fuente de verdad, la cadena es verificable.
4. **Negociación** — los títulos cambian de manos; las reglas de cumplimiento aguantan en cada transmisión.
5. **Financiación** — un titular pignora títulos y pide prestado contra ellos.
6. **Amortización** — cupones pagados, principal devuelto, tokens destruidos, registro cerrado.

Cada paso es imputable a una persona con nombre y apellidos en un [registro a prueba de manipulación](../../platform/audit-log.md). Cada restricción la impone el código y no una política interna. Y en ningún momento hizo falta que nadie sostuviera un título físico.

---

## Adónde ir ahora

<div class="grid cards" markdown>

-   **Hacer el trabajo**

    ---

    [Inversor](../workspaces/investor.md) · [Trader](../workspaces/trader.md) · [Emisor](../workspaces/issuer.md) · [Auditor](../workspaces/auditor.md)

-   **Profundizar**

    ---

    [Estándares de token](../../token-standards/index.md) · [Marcos jurídicos](../../legal/index.md) · [Componentes de cumplimiento](../../compliance/index.md)

-   **Aún tiene dudas**

    ---

    [Preguntas y respuestas](../faq.md) · [Glosario](../glossary.md)

</div>
