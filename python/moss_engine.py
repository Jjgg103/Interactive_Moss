# moss_engine.py
# Punto de entrada único del motor de cálculo. Java lo lanza como script
# (python moss_engine.py ...) o, en la versión empaquetada, como ejecutable
# generado con PyInstaller (moss_engine ...), sin necesidad de instalar Nexus.
#
# Subcomandos:
#   espectro     Calcula un espectro con los parámetros dados y lo guarda en un .txt
#   interactivo  Abre la ventana interactiva (sliders + ajuste)
#   solapar      Calcula el espectro de una muestra con varias fases (aleación) y el de cada fase
#   verificar    Descompone un espectro experimental y lo compara con las huellas de los materiales
#   refinar      Ajusta con Nexus un candidato de la verificación (fracción de cada fase)
#   comparar     Refina con Nexus los mejores candidatos y los ordena por el ajuste completo
#   editor       Proceso permanente que recalcula el espectro al editar las componentes (ver editor.py)
#   listar       Escribe Materiales.txt, Isotopos.txt, MaterialIsotopo.txt, DatosIsotopos.txt,
#                NuclearIsotopos.txt y DebyeMateriales.txt con lo que ofrece Nexus
#
# Los archivos que se generan (espectro, log, fit_id_*.txt de Nexus) se escriben
# en el directorio de trabajo, que Java fija en una carpeta del usuario.
import os
os.environ['LC_ALL'] = 'C'
os.environ['LC_NUMERIC'] = 'C'
os.environ['LANG'] = 'C'

import argparse


def crear_material(p):
    """Material de biblioteca con un sitio hiperfino. p: dict con las claves de las opciones
    de "espectro" (material, campo_magnetico, campo_theta, isotropico, isomer_shift, ...)."""
    import nexus as nx

    material = nx.Material.Template(getattr(nx.lib.material, p["material"]))

    site = nx.Hyperfine(
        magnetic_field = p["campo_magnetico"],
        magnetic_theta = p["campo_theta"],   # grados respecto al haz
        isotropic = p["isotropico"],
        isomer = p["isomer_shift"],          # Nota: usa 'isomer', no 'isomer_shift'
        quadrupole = p["cuadrupolo"],
        quadrupole_alpha = p["cuadrupolo_alpha"],
        quadrupole_beta = p["cuadrupolo_beta"],
        quadrupole_gamma = p["cuadrupolo_gamma"],
        quadrupole_asymmetry = p["cuadrupolo_asimetria"],
        broadening = p["ensanchamiento"],
        weight = 1.0
    )

    material.hyperfine_sites = [site]
    # El factor de Lamb-Mössbauer va en el material: en nx.Hyperfine se acepta pero no tiene efecto
    material.lamb_moessbauer = p["lamb_moessbauer"]
    return material


def calcular_transmision(capas, isotopo, velocities):
    import numpy as np
    import nexus as nx

    # nx.Sample existe en Nexus 1.2 y 2.0 (ForwardSample solo en 2.0)
    sample = nx.Sample(layers = capas)

    beam = nx.Beam(polarization = 0)

    exp = nx.Experiment(beam = beam,
                        objects = [sample],
                        isotope = getattr(nx.lib.moessbauer, isotopo))

    moessbauer_spectrum = nx.MoessbauerSpectrum(experiment = exp,
                                                velocity = velocities,
                                                id  = "spectrum")

    return np.real(np.array(moessbauer_spectrum.Calculate())).flatten()


# Puntos de la rejilla uniforme en la que se calcula con Nexus cuando hay forma de onda, y
# submuestras por canal para promediar la velocidad que recorre el transductor durante un canal
REJILLA_ONDA = 8192
SUBMUESTRAS = 16


def velocidades_canales(onda, vmin, vmax, canales):
    """
    Velocidad de la fuente en cada canal del multicanal durante un periodo del transductor:
    matriz canales × submuestras (los canales son intervalos de tiempo iguales).
    - triangular: aceleración constante; sube de vmin a vmax en medio periodo y vuelve.
    - sinusoidal: v = -cos(2πt); sube y vuelve, con los canales más juntos cerca de los extremos.
    - cuadrada:   velocidad constante por pasos; el canal i mide una sola velocidad, de vmin a vmax.
    """
    import numpy as np

    centro, amplitud = (vmin + vmax) / 2, (vmax - vmin) / 2
    if onda == "cuadrada":
        # Velocidad constante durante cada medida: no hay que promediar dentro del canal
        return (centro + amplitud * (-1 + (2 * np.arange(canales) + 1) / canales))[:, None]
    t = (np.arange(canales)[:, None] + (np.arange(SUBMUESTRAS) + 0.5) / SUBMUESTRAS) / canales
    if onda == "triangular":
        forma = np.where(t < 0.5, 4 * t - 1, 3 - 4 * t)
    else:
        forma = -np.cos(2 * np.pi * t)
    return centro + amplitud * forma


def comando_espectro(args):
    import numpy as np
    import nexus as nx

    layer = nx.Layer(id = "Layer",
                     material = crear_material(vars(args)),
                     thickness = args.espesor)

    if args.onda == "lineal":
        # Una velocidad por canal, en orden: lo que hacía siempre "Generar espectro"
        velocities = np.linspace(args.velocidad_min, args.velocidad_max, args.canales)
        intensity = calcular_transmision([layer], args.isotopo, velocities)
        datos = np.column_stack((velocities, intensity))
        np.savetxt(args.salida, datos, fmt='%f', header='Velocidad (mm/s), Intensidad', comments='')
        print(f"Espectro guardado en {os.path.abspath(args.salida)}")
        return

    # Nexus solo calcula bien sobre una rejilla de velocidades uniforme y ordenada: se calcula en
    # una rejilla densa y se interpola a la velocidad de cada submuestra; cada canal es la media
    # de sus submuestras (las cuentas se acumulan mientras la fuente recorre esas velocidades)
    rejilla = np.linspace(args.velocidad_min, args.velocidad_max, REJILLA_ONDA)
    t_rejilla = calcular_transmision([layer], args.isotopo, rejilla)
    v_sub = velocidades_canales(args.onda, args.velocidad_min, args.velocidad_max, args.canales)
    v_canal = v_sub.mean(axis=1)
    i_canal = np.interp(v_sub, rejilla, t_rejilla).mean(axis=1)

    # Plegado: en las ondas que suben y vuelven, el canal i y el N-1-i tienen la misma velocidad
    # y se suman (aquí, se promedian); en la cuadrada cada canal ya es una velocidad distinta
    if args.onda == "cuadrada":
        v_plegada, i_plegada = v_canal, i_canal
    else:
        mitad = args.canales // 2
        v_plegada = (v_canal[:mitad] + v_canal[::-1][:mitad]) / 2
        i_plegada = (i_canal[:mitad] + i_canal[::-1][:mitad]) / 2

    np.savetxt(args.salida, np.column_stack((v_plegada, i_plegada)), fmt='%f',
               header='Velocidad (mm/s), Intensidad', comments='')
    print(f"Espectro plegado guardado en {os.path.abspath(args.salida)}")
    if args.salida_canales:
        canales = np.arange(1, args.canales + 1)
        np.savetxt(args.salida_canales, np.column_stack((canales, v_canal, i_canal)), fmt=['%d', '%f', '%f'],
                   header='Canal, Velocidad (mm/s), Intensidad', comments='')
        print(f"Espectro por canal guardado en {os.path.abspath(args.salida_canales)}")


def comando_solapar(args):
    """
    Aleación o mezcla de fases: una sola muestra en la que cada fase ocupa una fracción del
    volumen, es decir, una capa de espesor fracción × espesor total (en transmisión el orden
    de las capas no importa). Así Nexus tiene en cuenta la saturación y la forma real de las
    líneas, que una suma de espectros no recoge.

    La entrada es un JSON con isotopo, velocidad_min, velocidad_max, canales, espesor (nm) y
    fases: lista de dicts con nombre, fraccion (peso relativo) y los parámetros de crear_material.
    La salida tiene una columna de velocidad y, para el total y para cada fase sola (en su capa),
    la transmisión y el fondo no resonante (mismo cálculo con f = 0), que sirve para normalizar.
    """
    import json
    import numpy as np
    import nexus as nx

    with open(args.entrada, encoding="utf-8") as f:
        datos = json.load(f)
    fases = datos["fases"]
    suma = sum(fase["fraccion"] for fase in fases)
    if not fases or suma <= 0:
        raise SystemExit("solapar: hace falta al menos una fase con fracción mayor que 0")
    velocities = np.linspace(datos["velocidad_min"], datos["velocidad_max"], datos["canales"])

    def capa(fase, resonante):
        material = crear_material(fase)
        if not resonante:
            material.lamb_moessbauer = 0.0   # sin absorción resonante: solo la electrónica
        return nx.Layer(material = material, thickness = datos["espesor"] * fase["fraccion"] / suma)

    def transmision(grupo, resonante):
        # Una fase con fracción 0 no está en la muestra: no absorbe nada
        capas = [capa(fase, resonante) for fase in grupo if fase["fraccion"] > 0]
        if not capas:
            return np.ones_like(velocities)
        return calcular_transmision(capas, datos["isotopo"], velocities)

    columnas = [velocities, transmision(fases, True), transmision(fases, False)]
    nombres = ["velocidad", "total", "total_fondo"]
    for i, fase in enumerate(fases, start=1):
        columnas += [transmision([fase], True), transmision([fase], False)]
        nombres += [f"fase{i}", f"fase{i}_fondo"]
        print(f"Fase {i} ({fase['nombre']}) calculada")

    np.savetxt(args.salida, np.column_stack(columnas), fmt='%.10g', header=' '.join(nombres), comments='')
    print(f"Solapamiento guardado en {os.path.abspath(args.salida)}")


def comando_verificar(args):
    import analisis
    analisis.comando_verificar(args)


def comando_refinar(args):
    import refinar
    refinar.comando_refinar(args)


def comando_comparar(args):
    import refinar
    refinar.comando_comparar(args)


def comando_editor(args):
    import editor
    editor.comando_editor(args)


def comando_interactivo(args):
    import InteractiveSpectrum
    InteractiveSpectrum.iniciar(args)


def comando_listar(args):
    import nexus as nx
    # Mismo formato que las listas de dir() que lee la interfaz Java.
    # Solo los materiales: dir() también devuelve módulos (clib, moessbauer...) que harían fallar el motor
    materiales = [nombre for nombre in dir(nx.lib.material)
                  if isinstance(getattr(nx.lib.material, nombre), nx.Material)]
    with open(os.path.join(args.carpeta, "Materiales.txt"), "w", encoding="utf-8") as f:
        f.write(str(materiales))
    with open(os.path.join(args.carpeta, "Isotopos.txt"), "w", encoding="utf-8") as f:
        f.write(str(dir(nx.lib.moessbauer)))

    # Isótopo Mössbauer que la biblioteca asigna a cada material (una línea "material=isótopo").
    # Los materiales sin isótopo no aparecen: en ellos no hay absorción resonante.
    nombres = {}
    for nombre in dir(nx.lib.moessbauer):
        etiqueta = getattr(getattr(nx.lib.moessbauer, nombre), "isotope", None)
        if isinstance(etiqueta, str) and etiqueta != "none":
            nombres.setdefault(etiqueta, nombre)
    with open(os.path.join(args.carpeta, "MaterialIsotopo.txt"), "w", encoding="utf-8") as f:
        for nombre in dir(nx.lib.material):
            material = getattr(nx.lib.material, nombre)
            if not isinstance(material, nx.Material):
                continue
            isotopo = nombres.get(getattr(material.isotope, "isotope", None))
            if isotopo is not None:
                f.write(f"{nombre}={isotopo}\n")

    # Datos para los controles físicos de la interfaz Java (temperatura en lugar de Lamb-Mössbauer)
    from nexus import theory
    from scipy.optimize import brentq

    # Energía de la transición (eV), masa (u) y spins de los estados fundamental y excitado de cada
    # isótopo: una línea "isótopo=energía;masa;spin_g;spin_e". Los spins dicen si las áreas de los
    # picos siguen las razones de una transición 1/2 -> 3/2; sin ellos la línea es "isótopo=energía;masa".
    with open(os.path.join(args.carpeta, "DatosIsotopos.txt"), "w", encoding="utf-8") as f:
        for nombre in dir(nx.lib.moessbauer):
            isotopo = getattr(nx.lib.moessbauer, nombre)
            if getattr(isotopo, "isotope", "none") != "none":
                linea = f"{nombre}={isotopo.energy!r};{isotopo.mass!r}"
                spins = (getattr(isotopo, "spin_ground", None), getattr(isotopo, "spin_excited", None))
                if None not in spins:
                    linea += f";{spins[0]!r};{spins[1]!r}"
                f.write(linea + "\n")

    # Datos nucleares para la verificación de espectros (analisis.py no carga Nexus): una línea
    # "isótopo=g_fundamental;g_excitado;anchura_natural;abundancia", con la anchura natural de
    # la línea en velocidad (mm/s: c·Γ/E) y la abundancia natural (0 a 1)
    with open(os.path.join(args.carpeta, "NuclearIsotopos.txt"), "w", encoding="utf-8") as f:
        for nombre in dir(nx.lib.moessbauer):
            isotopo = getattr(nx.lib.moessbauer, nombre)
            if getattr(isotopo, "isotope", "none") == "none":
                continue
            try:
                g_g, g_e = isotopo.gfactor_ground.value, isotopo.gfactor_excited.value
                anchura = 299792458e3 * isotopo.gamma / isotopo.energy
                from refinar import abundancia_natural
                abundancia = abundancia_natural(isotopo)
            except AttributeError:
                continue   # versión de Nexus sin estos datos
            f.write(f"{nombre}={g_g!r};{g_e!r};{anchura!r};{abundancia!r}\n")

    # Temperatura de Debye de cada material: la que, en el modelo de Debye a 300 K, da el factor
    # de Lamb-Mössbauer que trae Nexus (que es el de temperatura ambiente). Así los dos modos
    # de la interfaz coinciden a 300 K. Una línea "material=θ_D" (K); sin f en Nexus no hay línea.
    with open(os.path.join(args.carpeta, "DebyeMateriales.txt"), "w", encoding="utf-8") as f:
        for nombre in dir(nx.lib.material):
            material = getattr(nx.lib.material, nombre)
            if not isinstance(material, nx.Material):
                continue
            isotopo = nombres.get(getattr(material.isotope, "isotope", None))
            f_lm = material.lamb_moessbauer.value
            if isotopo is None or not 0.0 < f_lm < 1.0:
                continue
            iso = getattr(nx.lib.moessbauer, isotopo)
            theta = brentq(lambda t: theory.LambMoessbauerDebye(300.0, t, iso.energy, iso.mass) - f_lm, 5.0, 5000.0)
            f.write(f"{nombre}={theta:.1f}\n")


def argumentos_verificar(p):
    """Argumentos comunes de "verificar" y "refinar" (el espectro y los datos experimentales)."""
    p.add_argument("--archivo", required=True, help="Espectro: velocidad e intensidad, o cuentas por canal")
    # Calibración de un espectro por canal (una de las tres)
    p.add_argument("--calibracion-alfa-fe", help="Espectro de α-Fe por canal medido con el mismo transductor")
    p.add_argument("--calibracion", help="Calibración de Recoil (.cal)")
    p.add_argument("--velocidad-max", type=float, help="Velocidad máxima del transductor (mm/s), onda triangular")
    p.add_argument("--plegado", type=float, help="Canal de la velocidad máxima (desde 0); sin él se busca por simetría")
    # Datos experimentales: sin el argumento, libres (se ajustan)
    p.add_argument("--referencia-is", type=float, default=0.0,
                   help="mm/s que se suman al IS para tenerlo respecto al α-Fe (p. ej. 0.114 con fuente en Rh)")
    p.add_argument("--referencia-is-libre", action="store_true", help="Ajustar la referencia del IS con la biblioteca")
    p.add_argument("--escala-min", type=float, default=1.0,
                   help="Escala de velocidad (velocidad real = k · medida): mínimo de k; igual al máximo = conocida")
    p.add_argument("--escala-max", type=float, default=1.0, help="Máximo de k")
    p.add_argument("--formula", help="Fórmula química o elementos de la muestra: descarta materiales con otros elementos")
    p.add_argument("--temperatura", type=float, default=295.0, help="Temperatura de la medida (K)")
    p.add_argument("--temperatura-libre", action="store_true", help="Ajustar la temperatura con la biblioteca")
    p.add_argument("--carpeta-datos", help="Carpeta con DebyeMateriales.txt y MagnetismoMateriales.txt "
                   "(por defecto, la del primer archivo de huellas)")
    p.add_argument("--anchura-min", type=float, help="Anchura mínima de las líneas (mm/s)")
    p.add_argument("--pendiente", type=float, help="Pendiente de la línea base fija (por mm/s)")
    p.add_argument("--huellas", nargs="+", required=True, help="Archivos con las huellas de los materiales")
    p.add_argument("--isotopo", default="Fe57")
    p.add_argument("--salida-datos", default="Verificacion.txt")
    p.add_argument("--salida-informe", default="Verificacion_informe.txt")


def main():
    parser = argparse.ArgumentParser(prog="moss_engine")
    sub = parser.add_subparsers(dest="comando", required=True)

    p = sub.add_parser("espectro", help="Calcular un espectro Mössbauer")
    p.add_argument("--material", required=True)
    p.add_argument("--isotopo", required=True)
    p.add_argument("--campo-magnetico", type=float, default=0.0)
    p.add_argument("--campo-theta", type=float, default=0.0)
    p.add_argument("--isotropico", action="store_true")
    p.add_argument("--isomer-shift", type=float, default=0.0)
    p.add_argument("--cuadrupolo", type=float, default=0.0)
    p.add_argument("--cuadrupolo-alpha", type=float, default=0.0)
    p.add_argument("--cuadrupolo-beta", type=float, default=0.0)
    p.add_argument("--cuadrupolo-gamma", type=float, default=0.0)
    p.add_argument("--cuadrupolo-asimetria", type=float, default=0.0)
    p.add_argument("--ensanchamiento", type=float, default=1.0)
    p.add_argument("--lamb-moessbauer", type=float, default=0.75)
    p.add_argument("--espesor", type=float, default=5000)
    p.add_argument("--velocidad-min", type=float, default=-10.0)
    p.add_argument("--velocidad-max", type=float, default=10.0)
    p.add_argument("--canales", type=int, default=512)
    # Forma de onda del transductor (controles físicos). "lineal": una velocidad por canal, sin más
    p.add_argument("--onda", choices=["lineal", "triangular", "sinusoidal", "cuadrada"], default="lineal")
    p.add_argument("--salida", default="Spectrum.txt")
    p.add_argument("--salida-canales", help="Con forma de onda: archivo con el espectro por canal (sin plegar)")
    p.set_defaults(func=comando_espectro)

    # La ventana arranca con los valores del último espectro generado en Java y con su modo de controles
    p = sub.add_parser("interactivo", help="Abrir la ventana interactiva")
    p.add_argument("material")
    p.add_argument("isotopo")
    p.add_argument("--velocidad-min", type=float, default=-10.0)
    p.add_argument("--velocidad-max", type=float, default=10.0)
    p.add_argument("--modo", choices=["nexus", "fisico"], default="nexus")
    # Comunes a los dos modos. El isomer shift es el de 300 K (en modo físico se le suma el
    # Doppler de segundo orden); el espesor es el de la muestra, sin la inclinación (nm)
    p.add_argument("--isomer-shift", type=float, default=0.35)
    p.add_argument("--cuadrupolo", type=float, default=0.8)
    p.add_argument("--qs-sigma", type=float, default=0.05)
    p.add_argument("--cuadrupolo-asimetria", type=float, default=0.0)
    p.add_argument("--ensanchamiento", type=float, default=1.0)
    p.add_argument("--espesor", type=float, default=3000)
    p.add_argument("--angulo-muestra", type=float, default=0.0)
    # Modo "nexus"
    p.add_argument("--campo-magnetico", type=float, default=0.0)
    p.add_argument("--campo-theta", type=float, default=0.0)
    p.add_argument("--isotropico", action="store_true")
    p.add_argument("--cuadrupolo-alpha", type=float, default=0.0)
    p.add_argument("--cuadrupolo-beta", type=float, default=0.0)
    p.add_argument("--cuadrupolo-gamma", type=float, default=0.0)
    p.add_argument("--lamb-moessbauer", type=float, default=0.75)
    # Modo "fisico"
    p.add_argument("--temperatura", type=float, default=300.0)
    p.add_argument("--campo-externo", type=float, default=0.0)
    p.add_argument("--angulo-campo", type=float, default=0.0)
    p.add_argument("--debye", type=float, default=300.0)
    p.add_argument("--spin", default="0")
    p.add_argument("--temperatura-orden", type=float, default=0.0)
    p.add_argument("--campo-saturacion", type=float, default=0.0)
    p.add_argument("--antiferro", action="store_true")
    p.add_argument("--polvo", action=argparse.BooleanOptionalAction, default=True)
    p.add_argument("--razon-sextete", type=float, default=2.0)
    p.add_argument("--razon-doblete", type=float, default=1.0)
    p.set_defaults(func=comando_interactivo)

    p = sub.add_parser("solapar", help="Calcular el espectro de una muestra con varias fases")
    p.add_argument("--entrada", required=True, help="JSON con las fases (lo escribe la interfaz Java)")
    p.add_argument("--salida", default="Solapamiento.txt")
    p.set_defaults(func=comando_solapar)

    p = sub.add_parser("verificar", help="Verificar si un espectro experimental coincide con materiales conocidos")
    argumentos_verificar(p)
    p.set_defaults(func=comando_verificar)

    p = sub.add_parser("refinar", help="Refinar con Nexus un candidato de la verificación")
    argumentos_verificar(p)
    p.add_argument("--modelo", type=int, default=1, help="Descomposición (1 = la mejor)")
    p.add_argument("--hipotesis", type=int, default=1, help="Candidato (1 = el más probable; 0 = ninguno)")
    p.set_defaults(func=comando_refinar)

    p = sub.add_parser("comparar", help="Refinar con Nexus los mejores candidatos y ordenarlos")
    argumentos_verificar(p)
    p.add_argument("--modelo", type=int, default=1, help="Descomposición (1 = la mejor)")
    p.add_argument("--candidatos", type=int, default=3, help="Cuántos candidatos refinar (los más probables)")
    p.set_defaults(func=comando_comparar)

    p = sub.add_parser("editor", help="Editar las componentes de un espectro calibrado (lee peticiones de la entrada)")
    argumentos_verificar(p)
    p.set_defaults(func=comando_editor)

    p = sub.add_parser("listar", help="Generar los archivos de datos que lee la interfaz Java")
    p.add_argument("--carpeta", default=".")
    p.set_defaults(func=comando_listar)

    args = parser.parse_args()
    if hasattr(args, "velocidad_min") and not args.velocidad_min < args.velocidad_max:
        parser.error("--velocidad-min debe ser menor que --velocidad-max")
    if getattr(args, "onda", "lineal") in ("triangular", "sinusoidal") and args.canales % 2:
        parser.error("con onda triangular o sinusoidal el número de canales debe ser par (se pliega)")
    args.func(args)


if __name__ == "__main__":
    main()
