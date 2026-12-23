# Genera la versión instalable de Interactive_Moss para Windows.
#
#   1. PyInstaller convierte python\moss_engine.py en un ejecutable que incluye
#      Python, Nexus, sus DLLs (ceres, glog, nlopt, pagmo, tbb) y el runtime de
#      Visual C++ que necesitan.
#   2. javac + jar compilan la interfaz Java.
#   3. jpackage junta todo con un Java propio en una aplicación autónoma.
#
# El usuario final no necesita instalar Python, Nexus ni Java.
#
# Requisitos en la máquina donde se compila:
#   - Python 3.12 (los .whl de Nexus 1.2.0 para Windows llegan hasta cp312)
#   - Un JDK 25 con jpackage
#   - El runtime de Visual C++ 2015-2022 instalado (PyInstaller copia sus DLLs)
#
# Uso:
#   powershell -ExecutionPolicy Bypass -File empaquetado\build_windows.ps1 `
#       -Python C:\ruta\python.exe -NexusWheel C:\ruta\nexus-1.2.0-cp312-cp312-win_amd64.whl
#
# Parámetros opcionales:
#   -Tipo       app-image (por defecto), exe o msi (exe/msi necesitan WiX Toolset)
#   -Wix        carpeta de WiX (candle.exe, light.exe) si no está en el PATH
#   -Jdk        carpeta del JDK si jpackage no está en el PATH
#   -Ruedas     carpeta o URL con .whl ya descargados (pip --find-links)
#   -Version    versión de la aplicación (por defecto 1.1.1)
param(
    [Parameter(Mandatory = $true)][string]$Python,
    [Parameter(Mandatory = $true)][string]$NexusWheel,
    [string]$Tipo = "app-image",
    [string]$Jdk = "",
    [string]$Wix = "",
    [string]$Ruedas = "",
    [string]$Version = "1.1.1"
)
# "Continue": en PowerShell 5.1, con "Stop" cualquier línea que un programa externo
# escriba en stderr (PyInstaller registra todo ahí) detendría el script. Los errores
# de los programas externos se detectan con Comprobar y los de PowerShell con -ErrorAction Stop.
$ErrorActionPreference = "Continue"
$Nombre = "Interactive_Moss"
# No cambiar nunca: identifica la aplicación para que una versión nueva reemplace a la anterior
$UpgradeUuid = "d8ce9489-e7ac-4aaa-9f84-40be98fff555"

# Detiene el script si el último programa externo falló
function Comprobar($paso) {
    if ($LASTEXITCODE -ne 0) { throw "Falló: $paso (código $LASTEXITCODE)" }
}

$Raiz = Split-Path -Parent $PSScriptRoot
$Build = Join-Path $Raiz "build"
$Dist = Join-Path $Raiz "dist"
$Entrada = Join-Path $Build "entrada"   # contenido que jpackage copia junto al .jar
Set-Location $Raiz

$Javac = "javac"; $JarExe = "jar"; $Jpackage = "jpackage"
if ($Jdk) {
    $Javac = Join-Path $Jdk "bin\javac.exe"
    $JarExe = Join-Path $Jdk "bin\jar.exe"
    $Jpackage = Join-Path $Jdk "bin\jpackage.exe"
}

foreach ($d in @("$Build\clases", $Entrada, "$Dist\$Nombre")) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d -ErrorAction Stop }
}
New-Item -ItemType Directory -Force -Path $Build, $Dist, "$Entrada\python" -ErrorAction Stop | Out-Null

Write-Host "==> [1/3] Motor de cálculo (PyInstaller)"
# Entorno virtual limpio con solo lo necesario, para no arrastrar paquetes ajenos
$Venv = Join-Path $Build "venv-motor-win"
$VenvPy = Join-Path $Venv "Scripts\python.exe"
if (-not (Test-Path (Join-Path $Venv ".listo"))) {
    if (Test-Path $Venv) { Remove-Item -Recurse -Force $Venv }
    & $Python -m venv $Venv; Comprobar "crear el entorno virtual"
    $Origen = @()
    if ($Ruedas) { $Origen = @("--find-links", $Ruedas) }
    # Mismas versiones que en Linux
    & $VenvPy -m pip install -q --retries 10 --timeout 60 @Origen `
        numpy==2.1.3 scipy==1.16.0 matplotlib==3.10.0 pybaselines==1.2.1 pyinstaller
    Comprobar "instalar dependencias"
    & $VenvPy -m pip install -q --no-deps $NexusWheel; Comprobar "instalar Nexus"
    New-Item -ItemType File -Path (Join-Path $Venv ".listo") | Out-Null
}
& $VenvPy -c "import nexus"; Comprobar "importar Nexus (¿falta el runtime de Visual C++?)"

# Las listas de materiales e isótopos dependen de la versión de Nexus empaquetada
& $VenvPy python\moss_engine.py listar --carpeta "$Entrada\python"; Comprobar "generar listas"
# La tabla magnética y las huellas se escriben a mano: no las genera "listar"
Copy-Item python\MagnetismoMateriales.txt "$Entrada\python\"
Copy-Item python\HuellasMateriales.txt "$Entrada\python\"
Copy-Item LICENSE, AVISOS_TERCEROS.md $Entrada

& $VenvPy -m PyInstaller --noconfirm --clean --onedir `
    --name moss_engine `
    --paths python `
    --hidden-import InteractiveSpectrum `
    --hidden-import analisis `
    --hidden-import fisica `
    --hidden-import refinar `
    --hidden-import editor `
    --hidden-import PIL._tkinter_finder `
    --collect-all nexus `
    --distpath "$Build\pyinstaller\dist" `
    --workpath "$Build\pyinstaller\work" `
    --specpath "$Build\pyinstaller" `
    python\moss_engine.py
Comprobar "PyInstaller"
Copy-Item -Recurse "$Build\pyinstaller\dist\moss_engine" "$Entrada\motor" -ErrorAction Stop

Write-Host "==> [2/3] Interfaz Java"
$Fuentes = Get-ChildItem -Recurse -Filter *.java src\main\java | ForEach-Object { $_.FullName }
& $Javac --release 25 -encoding UTF-8 -d "$Build\clases" @Fuentes; Comprobar "javac"
& $JarExe --create --file "$Entrada\$Nombre.jar" `
    --main-class com.mycompany.interactive_moss.Interactive_Moss `
    -C "$Build\clases" .
Comprobar "jar"

Write-Host "==> [3/3] Aplicación autónoma (jpackage, tipo $Tipo)"
$Extra = @()
if ($Tipo -ne "app-image") {
    if ($Wix) { $env:PATH = "$Wix;$env:PATH" }
    # jpackage no sobrescribe un instalador anterior: se borra antes (falla aquí si está en uso)
    $Instalador = Join-Path $Dist "$Nombre-$Version.$Tipo"
    if (Test-Path $Instalador) { Remove-Item -Force $Instalador -ErrorAction Stop }
    $Extra = @("--win-menu", "--win-menu-group", "Interactive Moss", "--win-shortcut",
               "--win-shortcut-prompt", "--win-dir-chooser", "--win-upgrade-uuid", $UpgradeUuid,
               "--vendor", "Interactive Moss")
}
& $Jpackage --type $Tipo `
    --name $Nombre `
    --app-version $Version `
    --description "Simulador de espectroscopía Mössbauer" `
    --input $Entrada `
    --main-jar "$Nombre.jar" `
    --main-class com.mycompany.interactive_moss.Interactive_Moss `
    --add-modules java.desktop `
    --dest $Dist @Extra
Comprobar "jpackage"

if ($Tipo -eq "app-image") {
    $Zip = Join-Path $Dist "$Nombre-$Version-windows.zip"
    if (Test-Path $Zip) { Remove-Item -Force $Zip }
    Compress-Archive -Path "$Dist\$Nombre" -DestinationPath $Zip -ErrorAction Stop
    Write-Host ""
    Write-Host "Listo. Aplicación en $Dist\$Nombre ($Nombre.exe) y comprimida en $Zip"
} else {
    Write-Host ""
    Write-Host "Listo. Instalador en $Dist"
}
