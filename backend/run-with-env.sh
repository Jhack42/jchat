#!/bin/bash
# Script de ejecución de Spring Boot
# Toda la configuración está en application.yml

is_windows=false
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    is_windows=true
    ;;
esac

if [ "$is_windows" = false ]; then
  if [ -f "./gradlew" ]; then
    chmod +x ./gradlew
    if command -v dos2unix >/dev/null 2>&1; then
      dos2unix ./gradlew
    fi
  fi
fi

echo "Iniciando Quarkus en modo desarrollo..."
echo ""
echo "Puerto: 9016"
echo ""

if [ "$is_windows" = true ]; then
  exec ./gradlew.bat quarkusDev
else
  exec ./gradlew quarkusDev
fi
