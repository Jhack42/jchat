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

echo "Iniciando Spring Boot..."
echo ""
echo "Puerto: 9011"
echo "OAuth2: Google configurado en application.yml"
echo "Redirect URI: https://videobakend.jakdev.com/api/auth/google/callback"
echo ""

# Ejecutar Spring Boot
if [ "$is_windows" = true ]; then
  ./gradlew.bat bootRun
else
  ./gradlew bootRun
fi

echo ""
echo "Aplicación detenida"
