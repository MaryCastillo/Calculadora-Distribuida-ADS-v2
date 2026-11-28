#!/bin/bash
# Detiene solo los procesos lanzados por iniciar.sh (detiene nodos, celulas, GUI, clones y Gestor).
cd "$(dirname "$0")" || exit 1

if [ ! -f .pids ]; then
  echo "No hay .pids; nada que detener."
  exit 0
fi

while read -r pid; do
  [ -n "$pid" ] && kill "$pid" 2>/dev/null
done < .pids
rm -f .pids
echo "Procesos del proyecto detenidos."
