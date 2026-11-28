#!/bin/bash
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
./iniciar.sh
echo
read -n 1 -s -r -p "Presiona una tecla para cerrar esta ventana (el sistema sigue corriendo)..."
