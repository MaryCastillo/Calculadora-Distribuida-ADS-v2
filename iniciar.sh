#!/bin/bash
# Lanza 4 nodos + 16 servidores + 4 GUIs (arranque completo del sistema).
# Los logs quedan en logs/ y los PID en .pids
cd "$(dirname "$0")" || exit 1

if ! command -v java >/dev/null 2>&1 || ! command -v javac >/dev/null 2>&1; then
  echo "ERROR: no se encontro el JDK 21. Instalalo con: brew install --cask temurin@21"
  exit 1
fi

# Compilar si hace falta
if [ ! -f out/node/Node.class ]; then
  echo "Compilando..."
  mkdir -p out
  javac -d out $(find src -name '*.java') || { echo "ERROR de compilacion"; exit 1; }
fi

port_busy() { lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

if port_busy 6001; then
  echo "AVISO: el puerto 6001 ya esta en uso. El sistema parece estar corriendo."
  echo "Ejecuta ./detener.sh antes de reiniciar."
  exit 2
fi

mkdir -p logs
: > .pids

lanzar() { # nombre comando...
  local nombre="$1"; shift
  nohup "$@" > "logs/$nombre.log" 2>&1 &
  echo $! >> .pids
}

echo "[1/3] Arrancando los 4 nodos..."
lanzar N1 java -cp out node.Node N1 6001 localhost:6002 localhost:6003 localhost:6004
lanzar N2 java -cp out node.Node N2 6002 localhost:6001 localhost:6003 localhost:6004
lanzar N3 java -cp out node.Node N3 6003 localhost:6001 localhost:6002 localhost:6004
lanzar N4 java -cp out node.Node N4 6004 localhost:6001 localhost:6002 localhost:6003

for p in 6001 6002 6003 6004; do
  for _ in $(seq 1 20); do
    port_busy "$p" && { echo "  - Nodo en puerto $p: LISTO."; break; }
    sleep 1
  done
  port_busy "$p" || echo "  - AVISO: el puerto $p no respondio a tiempo."
done

echo "[2/3] Arrancando las 16 servidores..."
for n in 1 2 3 4; do
  port=$((6000 + n))
  for op in SUMA RESTA MULT DIV; do
    lanzar "S$n-$op" java -cp out server.CalculationServer "S$n-$op" "$op" localhost "$port"
  done
done
sleep 5

echo "[3/3] Arrancando las 4 GUIs..."
for n in 1 2 3 4; do
  lanzar "G$n" java -cp out client.CalculatorClient "G$n" localhost $((6000 + n))
done

echo
echo "Sistema lanzado: 4 nodos + 16 servidores + 4 GUIs."
echo "Logs en logs/. Para detener: ./detener.sh"
