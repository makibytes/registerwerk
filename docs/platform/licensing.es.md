---
title: Licencias
description: Qué partes de Registerwerk están bajo MIT, cuáles bajo GPL-3.0 y qué no puede conceder la licencia MIT.
---

# Licencias { #licensing }

Registerwerk se publica bajo la
[licencia MIT](https://github.com/makibytes/registerwerk/blob/main/LICENSE),
Copyright (c) 2026 makibytes, con las excepciones siguientes. La lista de archivos que prevalece está en
[THIRD-PARTY-NOTICES.md](https://github.com/makibytes/registerwerk/blob/main/THIRD-PARTY-NOTICES.md). Esta página es un resumen y no
constituye asesoramiento jurídico.

## Contratos inteligentes bajo GPL-3.0 { #gpl-30-smart-contracts }

Las implementaciones de referencia de [ERC-3643](../token-standards/erc3643.md) (T-REX) y ONCHAINID están bajo
GPL-3.0. Los contratos de Registerwerk que se basan en ellas también son **GPL-3.0**: el token ERC-3643, su
factory y su módulo de cumplimiento, el token ERC-3643 confidencial, el almacén de documentos, un script de
despliegue y sus pruebas. Cada archivo lo indica en su cabecera `SPDX-License-Identifier`.

!!! warning "Código compilado"
    Algunos contratos cuyo código fuente propio es MIT, como la dApp de ejemplo Bond Desk y la factory de tokens
    confidenciales, importan código GPL-3.0. Cuando distribuya su código compilado, trátelo como parte de una obra
    combinada bajo GPL-3.0. La imagen del desplegador de contratos de la demo contiene código de ese tipo.

El backend, los portales y el relayer no contienen código GPL-3.0 compilado. Hablan con los contratos
desplegados a través de sus interfaces.

## Zama: sin licencia de patentes { #zama-no-patent-licence }

!!! danger "Tokens confidenciales y uso comercial"
    Las bibliotecas de Zama que usan los [tokens confidenciales](../token-standards/confidential.md) están bajo la
    licencia BSD-3-Clause-Clear, que declara que **no se conceden derechos de patente**. Zama
    [describe](https://www.zama.ai/post/open-source) una licencia de patentes aparte para el uso comercial. La
    licencia MIT de Registerwerk no la concede ni puede concederla. Compruebe las condiciones vigentes de Zama
    antes de un uso comercial.

## Dependencias { #dependencies }

Las dependencias se descargan al compilar y conservan sus propias licencias. Si distribuye artefactos
compilados, también las distribuye a ellas. Los avisos recogen la última auditoría: ninguna dependencia de
ejecución está disponible solo bajo GPL, LGPL o AGPL, y se enumeran los componentes con copyleft débil (EPL,
CDDL). Los comandos para repetir la auditoría están en los avisos y en la
[lista de comprobación de versiones](releasing.md).

## Contribuciones { #contributions }

Las contribuciones se aceptan bajo la licencia del archivo que modifican. Véase
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md).
