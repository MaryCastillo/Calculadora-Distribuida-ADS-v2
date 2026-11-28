#!/bin/bash
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
./detener.sh
read -n 1 -s -r -p "Presiona una tecla para cerrar..."
