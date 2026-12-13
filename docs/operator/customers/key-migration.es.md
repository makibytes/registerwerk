---
title: Trasladar a un titular a un monedero nuevo
description: La migración de clave de titulares — cómo un titular cuya clave de monedero se ha perdido, robado o ya no es segura recibe sus posiciones en un monedero nuevo, y qué ocurre con los movimientos en la cadena que no ha hecho el registro.
---

# Trasladar a un titular a un monedero nuevo { #moving-a-holder-to-a-new-wallet }

!!! note "Traducción hecha por IA"
    Una IA tradujo esta página del inglés y ninguna persona la ha revisado. La referencia es la
    [versión en inglés](key-migration.md).

La clave del monedero de un titular puede perderse, ser robada o usar un esquema de firma en el que ya no se confía. Una
**migración de clave** traslada las posiciones de ese titular a un monedero nuevo sin necesitar la clave antigua. La
inscripción registral sigue siendo la misma, con su referencia, los derechos de terceros y las restricciones; solo cambia
la dirección del monedero, después de que la cadena se haya movido.

!!! note "Comportamiento de ingeniería, no una declaración jurídica"
    Que un cambio hecho así tenga efectos jurídicos sobre los derechos del titular depende del operador, del instrumento y
    de la jurisdicción. Registerwerk anota quién lo pidió, cómo se identificó al titular, quién lo aprobó y qué se movió.
    Véanse las [notas sobre la eWpG](../../legal/ewpg.md).

## Los pasos { #the-steps }

| Paso | Quién | Protección |
|---|---|---|
| Solicitud: monedero antiguo, monedero nuevo, motivo | El titular en el portal de clientes (**My positions → Move to a new wallet**), o un `REGISTRY_ADMIN` en su nombre | El titular debe firmar un texto con el monedero nuevo si es una dirección EVM |
| Comprobación de identidad: método y dónde se archiva la prueba | `REGISTRY_ADMIN` o `COMPLIANCE_OFFICER`, **no la persona que presentó la solicitud** | Step-up |
| Congelar el monedero antiguo (opcional) | `REGISTRY_ADMIN` | Ninguna, como toda congelación: no mueve nada |
| Mover las posiciones | `REGISTRY_ADMIN` | Step-up y un segundo aprobador (`HOLDER_KEY_MIGRATION`) |
| Confirmación | El registro, a partir de la cadena indexada | — |

En el lado del operador es **Key Migration** en el portal del operador (`/api/v1/holder-key-migrations`).

Una firma de la clave **antigua** nunca se acepta como prueba de nada: esa clave puede ser justamente la rota o la robada.
Identifique al titular de otra manera (en persona, por videoidentificación, con una declaración ante notario, devolviendo
la llamada a un contacto que ya tenga) y compruebe que la dirección nueva es realmente suya, sobre todo cuando no se ha
podido comprobar ninguna firma (monederos que no son EVM y solicitudes que presenta usted).

Una solicitud se rechaza cuando el titular o alguno de los dos monederos está sujeto a un
[Sperrvermerk](../../compliance/sperrvermerk.md), el monedero nuevo está registrado a otro titular o ya tiene uno de los
activos, alguno de los monederos tiene otra migración abierta o una orden de suscripción abierta, o la dirección nueva no
es del mismo tipo de cadena que la antigua.

Solo puede rechazarse (operador) o retirarse (titular, antes de la comprobación de identidad) mientras no se haya enviado
nada.

## Qué se mueve y cómo { #what-moves-how }

| Posición | Cómo se traslada |
|---|---|
| ERC-20 y ERC-3643 en una cadena EVM, ERC-20 en Starknet | El registro fuerza la transferencia. Se confirma cuando el saldo indexado y finalizado del monedero antiguo es cero y las unidades están en el nuevo |
| Cualquier otro estándar de token, incluidos Soroban (Stellar), Solana y Canton | Mueva las unidades con las herramientas del estándar y después **Record transfer**. Requiere una transferencia indexada y finalizada del monedero antiguo al nuevo; en Solana y Stellar, donde no se pueden observar las transferencias entre titulares, se acepta en su lugar una declaración escrita de cómo lo ha comprobado |
| Un activo sin despliegue | Solo se reasigna la inscripción registral |

- **ERC-3643** necesita antes el monedero nuevo en el registro de identidades. La primera ejecución lo registra; una vez
  confirmado, use **Send what is due** (de nuevo con un segundo aprobador).
- **Send what is due** puede repetirse sin riesgo. Omite lo que está en camino y repite lo que falló. Una posición que no
  se envió dice por qué (por ejemplo, el indexador del despliegue va atrasado).
- Mientras la migración está en curso, el monedero nuevo tiene una inscripción provisional de cero unidades, para que la
  transferencia pueda llegarle y la sincronización de titulares lo reconozca. Se cierra cuando han llegado las unidades.
- Cuando la cadena no mostraba nada en el monedero antiguo (nada emitido todavía) o no puede observarse, se conserva el
  número de unidades del propio registro.
- La cadena solo recibe la referencia `Registerwerk holder key migration <id>`, sin datos personales.
- Las posiciones a fecha de registro anteriores al traslado se atribuyen al monedero nuevo.

## Qué no se traslada { #what-does-not-move }

La página enumera lo que conserva el monedero antiguo, para que pueda retirarlo: un vínculo de monedero con una
organización ([vincular un monedero](../../customer/workspaces/company-admin.md#binding-a-wallet)), un permiso de
administrador de un token o una posición de préstamo abierta (que solo su propia clave puede cerrar). La clave antigua del
titular conserva esos derechos hasta que alguien los retire.

Un monedero antiguo congelado **sigue congelado**. Descongelarlo es una acción aparte con un segundo aprobador, y tras un
robo normalmente no hay motivo para hacerlo. El monedero antiguo se retira de la lista blanca o del registro de
identidades del token, así que ya no se le puede enviar nada.

## Con una rotura de algoritmo declarada { #under-a-declared-algorithm-break }

Con un algoritmo declarado BROKEN, el registro se niega a firmar con él, así que la congelación y la transferencia forzosa
necesitan una [ventana de emergencia](../security/algorithm-break-playbook.md#first-hour-contain). Ábrala durante el tiempo
que dure el trabajo y ciérrela después. Un monedero nuevo del mismo esquema roto solo es una mejora mientras la clave
antigua esté expuesta y la nueva no.

## Casos de divergencia { #divergence-cases }

El registro vigila las unidades que se han movido **sin él**: toda transferencia finalizada (que no sea una emisión) que
no haya enviado él mismo,

- que salga de un monedero con una migración abierta, desde que se presentó la solicitud, y
- en cualquier punto de una cadena cuyo esquema de firma de titulares esté declarado BROKEN, desde que el registro lo vio
  así por primera vez.

Un movimiento de un monedero sustituido a su nuevo monedero se espera una vez registrada la comprobación de identidad, se
haya hecho como se haya hecho. Cada uno de los demás abre un caso en **Key Migration**
(`/api/v1/register-divergences`), activa la alerta `RegisterDivergenceOpen`
(`registerwerk_register_divergence_open_cases`) y, para tokens ERC-20, ERC-721, ERC-1155 y ERC-3643, envía una **pausa**
del token. El caso dice qué pasó con la pausa; cuando el registro no puede pausar (otros estándares, o un algoritmo roto
sin ventana de emergencia), páuselo usted.

!!! warning "También cuenta la transferencia del propio titular"
    El registro no puede distinguir a un ladrón del titular: un titular que siga usando un monedero que se está migrando
    pausa el token para todos. Pida a los titulares que dejen de usar el monedero antiguo, o defina
    `REGISTER_DIVERGENCE_AUTO_PAUSE=false` y pause a mano.

Compare el movimiento con el registro, corrija lo que haya que corregir y cierre el caso con **Resolve** indicando lo que
ha encontrado (step-up). Un token pausado sigue pausado hasta que usted lo reanude, lo que requiere un segundo aprobador.

Solo se ve lo que registra el indexador: una cadena sin un indexador que funcione no se vigila, y las transferencias entre
titulares en Solana y Stellar no se pueden observar en absoluto.

Ajustes:
[`REGISTER_DIVERGENCE_INTERVAL`, `_AUTO_PAUSE`, `_LOOKBACK`](../configuration/environment-settings.md#register-calendar-and-holder-sync).
