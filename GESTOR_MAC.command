#!/bin/bash
# Doble clic: abre el Gestor de Servicios (con el sistema ya iniciado con INICIAR_MAC.command).
cd "$(dirname "$0")" || exit 1
export PATH="/opt/homebrew/bin:$PATH"
./gestor.sh
