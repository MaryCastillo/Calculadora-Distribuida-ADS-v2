#!/bin/bash
# Recompila los microservicios (microservicios/src) y regenera servicios/*.jar y el catalogo con sus SHA-256.
# Solo hace falta si modificas un microservicio: los .jar ya vienen construidos.
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
[ -f out/common/Microservice.class ] || { echo "ERROR: compila antes el programa base (ver COMO_COMPILAR.txt)."; exit 1; }
exec java -cp out microservicios/ConstruirServicios.java
