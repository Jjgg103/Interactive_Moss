# moss_engine.py
# Punto de entrada único del motor de cálculo. Java lo lanza como script
# (python moss_engine.py ...) o, en la versión empaquetada, como ejecutable
# generado con PyInstaller (moss_engine ...), sin necesidad de instalar Nexus.
#
# Subcomandos:
#   espectro     Calcula un espectro con los parámetros dados y lo guarda en un .txt
#   interactivo  Abre la ventana interactiva (sliders + ajuste)
#   listar       Escribe Materiales.txt, Isotopos.txt, MaterialIsotopo.txt, DatosIsotopos.txt
#                y DebyeMateriales.txt con lo que ofrece Nexus
#
# Los archivos que se generan (espectro, log, fit_id_*.txt de Nexus) se escriben
# en el directorio de trabajo, que Java fija en una carpeta del usuario.
import os
os.environ['LC_ALL'] = 'C'
os.environ['LC_NUMERIC'] = 'C'
os.environ['LANG'] = 'C'

import argparse
import sys


def comando_espectro(args):
    import numpy as np
    import nexus as nx

    material = nx.Material.Template(getattr(nx.lib.material, args.material))

    layer = nx.Layer(id = "Layer",
                     material = material,
                     thickness = args.espesor)

    site = nx.Hyperfine(
        magnetic_field = args.campo_magnetico,
        magnetic_theta = args.campo_theta,   # grados respecto al haz
        isotropic = args.isotropico,
        isomer = args.isomer_shift,          # Nota: usa 'isomer', no 'isomer_shift'
        quadrupole = args.cuadrupolo,
        quadrupole_alpha = args.cuadrupolo_alpha,
        quadrupole_beta = args.cuadrupolo_beta,
        quadrupole_gamma = args.cuadrupolo_gamma,
        quadrupole_asymmetry = args.cuadrupolo_asimetria,
        broadening = args.ensanchamiento,
        weight = 1.0
    )

    material.hyperfine_sites = [site]
    # El factor de Lamb-Mössbauer va en el material: en nx.Hyperfine se acepta pero no tiene efecto
    material.lamb_moessbauer = args.lamb_moessbauer

    # nx.Sample existe en Nexus 1.2 y 2.0 (ForwardSample solo en 2.0)
    sample = nx.Sample(layers = [layer])

    beam = nx.Beam(polarization = 0)

    exp = nx.Experiment(beam = beam,
                        objects = [sample],
                        isotope = getattr(nx.lib.moessbauer, args.isotopo))

    velocities = np.linspace(args.velocidad_min, args.velocidad_max, args.canales)

    moessbauer_spectrum = nx.MoessbauerSpectrum(experiment = exp,
                                                velocity = velocities,
                                                id  = "spectrum")

    intensity = np.real(np.array(moessbauer_spectrum.Calculate())).flatten()

    datos = np.column_stack((velocities, intensity))
    np.savetxt(args.salida, datos, fmt='%f', header='Velocidad (mm/s), Intensidad', comments='')
    print(f"Espectro guardado en {os.path.abspath(args.salida)}")


def comando_interactivo(args):
    # InteractiveSpectrum lee material e isótopo de sys.argv y arranca la ventana al importarse
    sys.argv = [sys.argv[0], args.material, args.isotopo,
                str(args.velocidad_min), str(args.velocidad_max)]
    import InteractiveSpectrum  # noqa: F401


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
    p.add_argument("--salida", default="Spectrum.txt")
    p.set_defaults(func=comando_espectro)

    p = sub.add_parser("interactivo", help="Abrir la ventana interactiva")
    p.add_argument("material")
    p.add_argument("isotopo")
    p.add_argument("--velocidad-min", type=float, default=-10.0)
    p.add_argument("--velocidad-max", type=float, default=10.0)
    p.set_defaults(func=comando_interactivo)

    p = sub.add_parser("listar", help="Generar los archivos de datos que lee la interfaz Java")
    p.add_argument("--carpeta", default=".")
    p.set_defaults(func=comando_listar)

    args = parser.parse_args()
    if hasattr(args, "velocidad_min") and not args.velocidad_min < args.velocidad_max:
        parser.error("--velocidad-min debe ser menor que --velocidad-max")
    args.func(args)


if __name__ == "__main__":
    main()
