#!/bin/bash
# Compila el programa base (src -> out). Requiere el JDK 21.
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
command -v javac >/dev/null 2>&1 || { echo "ERROR: no se encontro el JDK 21. Instalalo con: brew install --cask temurin@21"; exit 1; }
rm -rf out && mkdir out && javac -d out $(find src -name '*.java') && echo "Compilacion correcta (carpeta out)."
