#!/usr/bin/env bash
# Genera la versión instalable de Interactive_Moss para Linux.
#
#   1. PyInstaller convierte python/moss_engine.py en un ejecutable que incluye
#      Python, Nexus y sus librerías nativas (ceres, glog, lapack...).
#   2. javac + jar compilan la interfaz Java.
#   3. jpackage junta todo con un Java propio en una aplicación autónoma
#      y, si se pide, en un paquete .deb.
#
# El usuario final no necesita instalar Python, Nexus ni Java.
#
# Uso:  empaquetado/build_linux.sh [app-image|deb|rpm]   (por defecto: app-image)
# Variables: PYTHON (intérprete donde está instalado Nexus), VERSION
set -euo pipefail

TIPO="${1:-app-image}"
PYTHON="${PYTHON:-$HOME/anaconda3/bin/python}"
VERSION="${VERSION:-1.1.1}"
NOMBRE="Interactive_Moss"

RAIZ="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$RAIZ/build"
DIST="$RAIZ/dist"
ENTRADA="$BUILD/entrada"   # contenido que jpackage copia junto al .jar

cd "$RAIZ"
rm -rf "$BUILD/clases" "$ENTRADA" "$DIST/$NOMBRE"
mkdir -p "$BUILD" "$DIST" "$ENTRADA/python"

echo "==> [1/3] Motor de cálculo (PyInstaller)"
# Se empaqueta desde un entorno virtual limpio con solo lo necesario: si se usa
# directamente Anaconda, PyInstaller arrastra TensorFlow, MKL, pandas... (>3 GB)
VENV="$BUILD/venv-motor"
if [ ! -f "$VENV/.listo" ]; then
    rm -rf "$VENV"
    "$PYTHON" -m venv "$VENV"
    # Mismas versiones que el entorno donde se compiló Nexus
    "$VENV/bin/pip" install -q --retries 10 --resume-retries 10 --timeout 60 numpy==2.1.3 scipy==1.16.0 matplotlib==3.10.0 pybaselines==1.2.1 pyinstaller
    touch "$VENV/.listo"
fi
# Nexus no está en PyPI y compilarlo es complicado: se copia el ya instalado
NEXUS_ORIGEN="$("$PYTHON" -c 'import nexus, os; print(os.path.dirname(nexus.__file__))')"
SITE="$("$VENV/bin/python" -c 'import sysconfig; print(sysconfig.get_paths()["purelib"])')"
rm -rf "$SITE"/nexus "$SITE"/nexus-*.dist-info
cp -r "$NEXUS_ORIGEN" "$SITE/nexus"
cp -r "$(dirname "$NEXUS_ORIGEN")"/nexus-*.dist-info "$SITE/"   # metadatos (versión)
"$VENV/bin/python" -c 'import nexus' || { echo "Nexus no funciona en el entorno limpio"; exit 1; }

"$VENV/bin/python" -m PyInstaller --noconfirm --clean --onedir \
    --name moss_engine \
    --paths python \
    --hidden-import InteractiveSpectrum \
    --hidden-import analisis \
    --hidden-import fisica \
    --hidden-import refinar \
    --hidden-import editor \
    --hidden-import PIL._tkinter_finder \
    --collect-all nexus \
    --exclude-module PyQt5 --exclude-module PyQt6 \
    --exclude-module PySide2 --exclude-module PySide6 \
    --exclude-module IPython --exclude-module jupyter_client \
    --distpath "$BUILD/pyinstaller/dist" \
    --workpath "$BUILD/pyinstaller/work" \
    --specpath "$BUILD/pyinstaller" \
    python/moss_engine.py
cp -r "$BUILD/pyinstaller/dist/moss_engine" "$ENTRADA/motor"
cp python/Materiales.txt python/Isotopos.txt python/MaterialIsotopo.txt \
   python/DatosIsotopos.txt python/DebyeMateriales.txt python/MagnetismoMateriales.txt \
   python/HuellasMateriales.txt python/NuclearIsotopos.txt "$ENTRADA/python/"

cp LICENSE AVISOS_TERCEROS.md "$ENTRADA/"

echo "==> [2/3] Interfaz Java"
javac --release 25 -encoding UTF-8 -d "$BUILD/clases" $(find src/main/java -name '*.java')
jar --create --file "$ENTRADA/$NOMBRE.jar" \
    --main-class com.mycompany.interactive_moss.Interactive_Moss \
    -C "$BUILD/clases" .

echo "==> [3/3] Aplicación autónoma (jpackage, tipo $TIPO)"
# El Java incluido se crea aparte para quitarle los símbolos de depuración nativos (*.debuginfo):
# algunos JDK de distribución (Debian 25.0.5) los traen, jlink los copia y el Java incluido pasa
# de ~90 MB a ~820 MB
RUNTIME="$BUILD/runtime"
rm -rf "$RUNTIME"
jlink --add-modules java.desktop --strip-native-commands --strip-debug --no-man-pages \
    --no-header-files --output "$RUNTIME"
find "$RUNTIME" -name '*.debuginfo' -delete
jpackage --type "$TIPO" \
    --name "$NOMBRE" \
    --app-version "$VERSION" \
    --description "Simulador de espectroscopía Mössbauer" \
    --input "$ENTRADA" \
    --main-jar "$NOMBRE.jar" \
    --main-class com.mycompany.interactive_moss.Interactive_Moss \
    --runtime-image "$RUNTIME" \
    --dest "$DIST" \
    $( [ "$TIPO" != "app-image" ] && echo "--linux-shortcut --linux-menu-group Education" )

echo
echo "Listo. Resultado en $DIST"
[ "$TIPO" = "app-image" ] && echo "Ejecutar con: $DIST/$NOMBRE/bin/$NOMBRE"
exit 0
