#!/bin/bash
# Ejecuta la prueba automatica de los escenarios 4 a 8: levanta el sistema completo, lo prueba y lo detiene.
# Resultado en pruebas/resultado_escenarios.txt (dura unos 2 minutos).
cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:$PATH"
[ -f out/node/Node.class ] || { echo "ERROR: compila antes (ver COMO_COMPILAR.txt)."; exit 1; }
./detener.sh >/dev/null 2>&1
mkdir -p pruebas/out
javac -cp out -d pruebas/out pruebas/PruebaEscenarios.java || exit 1
java -cp out:pruebas/out PruebaEscenarios 2>&1 | tee pruebas/resultado_escenarios.txt
exit ${PIPESTATUS[0]}
