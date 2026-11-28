#!/bin/bash
# Abre el Gestor de Servicios (ventana). Uso: ./gestor.sh [host] [puerto]   (por defecto localhost 6001)
cd "$(dirname "$0")" || exit 1
command -v java >/dev/null 2>&1 || { echo "ERROR: no se encontro Java. Instala el JDK 21."; exit 1; }
[ -f out/manager/ServiceManager.class ] || { echo "ERROR: falta compilar (ver COMO_COMPILAR.txt)."; exit 1; }
[ -f servicios/catalogo.properties ] || { echo "ERROR: falta servicios/. Ejecuta ./construir_servicios.sh"; exit 1; }
[ -f .pids ] && echo $$ >> .pids
exec java -cp out manager.ServiceManager "${1:-localhost}" "${2:-6001}"
