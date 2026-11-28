#!/bin/bash
# Ejecuta los escenarios 1 a 3 con las 4 GUI reales: abre las ventanas, envia las operaciones,
# provoca las fallas y guarda las capturas en capturas/. Resultado en pruebas/resultado_gui.txt (~1 min).
cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:$PATH"
[ -f out/node/Node.class ] || { echo "ERROR: compila antes (./compilar.sh)."; exit 1; }
./detener.sh >/dev/null 2>&1
mkdir -p pruebas/out
javac -cp out -d pruebas/out pruebas/PruebaGUI.java || exit 1
java -cp out:pruebas/out PruebaGUI 2>&1 | tee pruebas/resultado_gui.txt
exit ${PIPESTATUS[0]}
