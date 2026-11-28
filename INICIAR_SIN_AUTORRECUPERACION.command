#!/bin/bash
# Doble clic: arranca todo con la autorrecuperacion APAGADA (para los escenarios 1 a 3 del video).
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
export JAVA_TOOL_OPTIONS=-Dads.heal=false
./detener.sh >/dev/null 2>&1
./iniciar.sh
echo
echo "Autorrecuperacion APAGADA. Para los escenarios 4 a 8 usa DETENER_MAC y luego INICIAR_MAC."
read -n 1 -s -r -p "Presiona una tecla para cerrar esta ventana (el sistema sigue corriendo)..."
