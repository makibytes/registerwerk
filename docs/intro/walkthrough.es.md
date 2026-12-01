---
title: Una emisión de principio a fin
description: Un bono, desde el borrador del emisor hasta las posiciones de los inversores, en los portales de cliente y de operador, con vídeo y capturas.
---

# Una emisión de principio a fin { #an-issuance-from-start-to-finish }

Un bono va del borrador del emisor a las posiciones de dos inversores. El emisor y los inversores usan el portal del cliente; el personal del registro, el portal del operador. Las imágenes y el vídeo proceden de una ejecución con script sobre la pila de demostración. Todas las empresas y personas son ficticias.

!!! note "Qué es real aquí"
    El token es un contrato ERC-20 real en la cadena de desarrollo local de la demo (Anvil, con el identificador de cadena de Sepolia). No se toca ninguna red pública. **No se mueve dinero:** el paso de pago registra la confirmación del registrador de que el dinero llegó. El recorrido muestra cómo se comporta el software, no que una emisión sea lícita.

<video controls preload="metadata" width="100%" poster="../../../assets/walkthrough/01-issuer-draft.png">
  <source src="../../../assets/walkthrough/issuance.mp4" type="video/mp4">
  Su navegador no puede reproducir el vídeo; las capturas siguientes muestran los mismos pasos.
</video>

## 1. El emisor redacta un bono { #draft }

El emisor describe el instrumento, elige la jurisdicción, adjunta un term sheet, selecciona Ethereum, testnet y ERC-20 y envía el borrador para su aprobación.

![El formulario de nueva emisión en el portal del cliente](../assets/walkthrough/01-issuer-draft.png)

## 2. El registrador revisa y aprueba { #review-and-approve }

La emisión aparece en el portal del operador. La lista KYC de esta pantalla informa a quien revisa; la aprobación es posible aunque aún indique documentos pendientes, como ocurre con esta empresa de demostración.

![La emisión en revisión en el portal del operador](../assets/walkthrough/02-registrar-review.png)

## 3. El emisor despliega, el registrador emite { #deploy-and-issue }

El emisor despliega el token desde el portal del cliente. Cuando el despliegue es final, el registrador marca el activo como emitido, lo que abre el mercado primario.

![El despliegue confirmado](../assets/walkthrough/03-registrar-deployment.png)

## 4. Dos inversores suscriben { #subscribe }

Cada inversor introduce el identificador del activo, que le comunica el emisor, una wallet ya vinculada a su empresa y el importe. Juntos piden 12 000 unidades de una emisión de 10 000.

![La orden de suscripción de un inversor](../assets/walkthrough/04-investor-order.png)

## 5. El registrador adjudica { #allocate }

La segunda orden se reduce a 4 000 unidades. El portal del cliente no tiene una pantalla en la que el emisor adjudique, aunque la API lo permite.

![La adjudicación de una emisión sobresuscrita](../assets/walkthrough/05-registrar-allocation.png)

## 6. Los inversores aceptan { #accept }

Cada inversor acepta la adjudicación y recibe una referencia de pago y un plazo.

![Las instrucciones de pago tras aceptar](../assets/walkthrough/06-investor-payment.png)

## 7. Confirmar el pago y presentar la liquidación { #file-the-settlement }

Con un código de un solo uso, el registrador confirma que el pago llegó. Liquidar también admite la wallet del inversor en el token, por lo que requiere un **segundo aprobador**: el diálogo presenta la solicitud exacta y espera. En este bono una unidad es un euro y aún no hay condiciones del bono, así que el software no puede calcular el importe debido y registra el que introduce el registrador ([limitaciones conocidas](../platform/known-limitations.md)).

![El diálogo de liquidación a la espera de un segundo aprobador](../assets/walkthrough/07-registrar-four-eyes.png)

## 8. Una segunda persona aprueba { #second-approval }

Un responsable de cumplimiento ve la solicitud exacta en su bandeja de aprobaciones y la aprueba con su propio código. La aprobación es de un solo uso y está ligada a esa solicitud.

![La solicitud en la bandeja del segundo aprobador](../assets/walkthrough/08-approver-inbox.png)

## 9. El inversor tiene la posición { #position }

El registrador confirma entonces con su propio código. Una sola transacción `mintAndWhitelist` incluye la wallet en la lista blanca y acuña. La orden queda pendiente hasta que la acuñación es final e indexada, aquí por el [indexador de respaldo por RPC](../operator/indexers/evm-rpc.md); después la sincronización de titulares abona el registro.

![La nueva posición en la cartera del inversor](../assets/walkthrough/09-investor-position.png)

## 10. El emisor ve el registro { #register }

La vista del emisor enumera a los dos inversores con sus unidades.

![Los titulares del registro en la vista del emisor](../assets/walkthrough/10-issuer-register.png)

## Grabarlo usted mismo { #record-it-yourself }

El script falla ante errores de página, errores de consola y peticiones fallidas. Necesita una pila recién sembrada, porque crea precisamente este bono.

```bash
docker compose down -v && docker compose up -d --build --wait   # with a copy of .env.example.test
cd docs && npm ci && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```
