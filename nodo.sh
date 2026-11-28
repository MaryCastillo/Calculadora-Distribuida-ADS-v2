#!/bin/bash
# Arranca (o reinicia) uno de los 4 nodos de la malla. Uso: ./nodo.sh 3   (inicia N3 en el puerto 6003)
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
n="${1:?Uso: ./nodo.sh <1-4>}"
peers=""; for m in 1 2 3 4; do [ "$m" != "$n" ] && peers="$peers localhost:$((6000+m))"; done
mkdir -p logs
nohup java -cp out node.Node "N$n" "$((6000+n))" $peers > "logs/N$n-reinicio.log" 2>&1 &
[ -f .pids ] && echo $! >> .pids
echo "Nodo N$n iniciado en el puerto $((6000+n))."
