#!/bin/bash
# Doble clic: vuelve a levantar el nodo N3 (escenario 8 del video).
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
./nodo.sh 3
read -n 1 -s -r -p "Presiona una tecla para cerrar esta ventana..."
