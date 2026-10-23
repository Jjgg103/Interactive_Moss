# refinar.py
# Refinamiento con Nexus de una hipótesis de la verificación (subcomando "refinar" de moss_engine).
#
# La verificación (analisis.py) descompone el espectro con lorentzianas en la aproximación de
# absorbente delgado: rápida, pero no tiene en cuenta la saturación de una muestra gruesa ni
# da la cantidad de cada fase (las áreas dependen del factor de Lamb-Mössbauer y del espesor).
# Aquí se toma una hipótesis (materiales con sus sitios) y se ajusta con el cálculo completo de
# Nexus: una capa por material, con los sitios hiperfinos de los componentes como punto de
# partida. El resultado es el espectro ajustado, los parámetros refinados con su error y la
# fracción del hierro que hay en cada fase (a partir del espesor de cada capa).
import re
import time

import numpy as np

import analisis
from fisica import angulo_doblete, angulo_sextete, lamb_moessbauer

PUNTOS_DISTRIBUCION = 31
# Asimetría por debajo de la cual el componente se trata como polvo isótropo
TOLERANCIA_TEXTURA = 0.05
ESPESOR_INICIAL = 1000.0     # nm, antes de escalar a la profundidad de los datos
# Material de la capa con los componentes sin identificar: un óxido genérico del isótopo (la
# composición solo afecta a la absorción electrónica y al número de átomos por espesor). Sin
# entrada, el elemento puro de la biblioteca de Nexus.
MATERIAL_GENERICO = {"Fe57": "Fe2O3", "Sn119": "SnO2"}


def isotopo_nexus():
    import nexus as nx
    return getattr(nx.lib.moessbauer, analisis.ISO.nombre)


def material_generico():
    nombre = analisis.ISO.nombre
    return MATERIAL_GENERICO.get(nombre, re.sub(r"\d.*", "", nombre))


def composicion(formula):
    """'C34H32FeN4O4' → [['C', 34], ['H', 32], ['Fe', 1], ['N', 4], ['O', 4]]."""
    partes = re.findall(r"([A-Z][a-z]?)(\d*\.?\d*)", formula)
    return [[e, float(n) if n else 1.0] for e, n in partes]


def material_nexus(mat, temperatura):
    """
    Material de Nexus para una huella: el de la biblioteca de Nexus si existe; si no, uno con la
    fórmula y la densidad de la huella; si no hay, el genérico. Devuelve el material y si su
    composición es la real (para que la fracción de hierro sea fiable).
    """
    import nexus as nx

    if mat is not None and hasattr(nx.lib.material, mat["nexus"]):
        return nx.Material.Template(getattr(nx.lib.material, mat["nexus"])), True
    iso = isotopo_nexus()
    if mat is not None and mat.get("formula") and mat.get("densidad"):
        f = lamb_moessbauer(temperatura, mat["debye"], iso.energy, iso.mass)
        return nx.Material(composition=composicion(mat["formula"]), density=mat["densidad"],
                           isotope=iso, abundance=iso.natural_abundance, lamb_moessbauer=f), True
    generico = material_generico()
    if not hasattr(nx.lib.material, generico):
        raise SystemExit(f"refinar: Nexus no tiene un material de {analisis.ISO.nombre} para los componentes sin identificar")
    return nx.Material.Template(getattr(nx.lib.material, generico)), False


def orientacion(tipo, c):
    """
    Textura del componente como orientación fija en Nexus (o isótropo si no la hay), con las
    mismas fórmulas que el modo físico de la interfaz:
    - doblete: razón A+/A- r → ángulo β del gradiente con el haz; con r < 1 la línea intensa es
      la de la izquierda, que con β se consigue cambiando el signo del QS (y usando 1/r).
    - sextete: razón A2/A3 x → ángulo θ del campo con el haz; el gradiente, paralelo al campo
      (así el parámetro quadrupole de Nexus sigue siendo 2ε).
    Devuelve los argumentos de nx.Hyperfine y el signo del QS.
    """
    b = analisis.base(tipo)
    if b == "doblete" and abs(c["razon"] - 1) > TOLERANCIA_TEXTURA:
        r, signo = (c["razon"], 1.0) if c["razon"] >= 1 else (1 / c["razon"], -1.0)
        return {"isotropic": False, "quadrupole_beta": angulo_doblete(r)}, signo
    if b == "sextete" and abs(c["razon23"] - 2) > 2 * TOLERANCIA_TEXTURA:
        theta = angulo_sextete(c["razon23"])
        return {"isotropic": False, "magnetic_theta": theta, "quadrupole_beta": theta}, 1.0
    return {"isotropic": True}, 1.0


def sitio_nexus(tipo, c, peso, ident):
    """Sitio hiperfino de Nexus con los valores del componente (ya en la escala real) y los
    parámetros que se ajustan. 2ε del sextete = parámetro quadrupole de Nexus (campo y gradiente
    paralelos); QS del doblete = quadrupole. La textura queda fija (ver orientacion)."""
    import nexus as nx

    b = analisis.base(tipo)
    angulos, signo = orientacion(tipo, c)
    h = nx.Hyperfine(id=ident, weight=peso, isomer=float(c["is"]),
                     quadrupole=signo * float(c.get("qs", 0.0)) if b != "singlete" else 0.0,
                     magnetic_field=float(c.get("campo", 0.0)) if b == "sextete" else 0.0,
                     broadening=max(float(c["anchura"]) / analisis.ISO.anchura_natural - 1.0, 1.0), **angulos)
    # Límites alrededor del punto de partida: el ajuste refina, no busca otra solución
    h.isomer.fit = True
    h.isomer.id = ident + " IS"
    h.isomer.min, h.isomer.max = h.isomer.value - 0.5, h.isomer.value + 0.5
    h.broadening.fit = True
    h.broadening.id = ident + " ensanchamiento"
    h.broadening.min, h.broadening.max = 0.5, max(3 * h.broadening.value, 5.0)
    if b != "singlete":
        h.quadrupole.fit = True
        h.quadrupole.id = ident + " QS"
        h.quadrupole.min, h.quadrupole.max = h.quadrupole.value - 1.0, h.quadrupole.value + 1.0
    if b == "sextete":
        h.magnetic_field.fit = True
        h.magnetic_field.id = ident + " B"
        h.magnetic_field.min, h.magnetic_field.max = 0.7 * h.magnetic_field.value, 1.3 * h.magnetic_field.value
    if tipo == "sextete_dist":
        dist = nx.lib.distribution.Gaussian(PUNTOS_DISTRIBUCION, 2.3548 * float(c["sigma_campo"]))
        h.SetMagneticFieldDistribution(dist)
    elif tipo == "doblete_dist":
        dist = nx.lib.distribution.Gaussian(PUNTOS_DISTRIBUCION, 2.3548 * float(c["sigma_qs"]))
        h.SetQuadrupoleDistribution(dist)
    return h


def construir_fases(m, hip, materiales, escala, referencia, temperatura):
    """Fases de la muestra: una por material de la hipótesis y una por cada componente sin
    identificar (así la cantidad de cada uno sale de su espesor, sin pesos entre sitios). Cada
    fase: nombre, material de Nexus, si la composición es fiable, y sus componentes."""
    _, comps = analisis.desempaquetar(m.x, m.tipos)
    reales = []
    for t, c in zip(m.tipos, comps):
        r = dict(c)
        r["is"] = escala * c["is"] + referencia
        for n in ("qs", "campo", "anchura", "sigma_qs", "sigma_campo"):
            if n in r:
                r[n] = escala * c[n]
        if analisis.base(t) == "doblete":
            r["qs"] = abs(r["qs"])
        reales.append(r)
    por_nombre = {mat["nombre"]: mat for mat in materiales}
    asignacion = hip["asignacion"] if hip else {}
    fases = []
    for nombre in (hip["materiales"] if hip else []):
        indices = sorted(i for i, a in asignacion.items() if a[0] == nombre)
        material, fiable = material_nexus(por_nombre.get(nombre), temperatura)
        fases.append({"nombre": nombre, "nexus": por_nombre[nombre]["nexus"] if nombre in por_nombre else "-",
                      "material": material, "fiable": fiable, "componentes": indices})
    for i in range(len(m.tipos)):
        if i not in asignacion:
            material, _ = material_nexus(None, temperatura)
            fases.append({"nombre": f"sin identificar ({i + 1})", "nexus": "-", "material": material,
                          "fiable": False, "componentes": [i]})
    return fases, reales


def calcular(capas, velocidad):
    import nexus as nx

    exp = nx.Experiment(beam=nx.Beam(polarization=0), objects=[nx.Sample(layers=capas)],
                        isotope=isotopo_nexus())
    return np.real(np.array(nx.MoessbauerSpectrum(experiment=exp, velocity=velocidad).Calculate())).flatten()


def refinar(v, y, sigma, m, hip, materiales, opc):
    """Ajuste con Nexus de la hipótesis hip del modelo m. Devuelve un dict con el resultado."""
    import nexus as nx

    escala = hip["escala"] if hip else (1.0 if not opc.escala_libre else 1.0)
    referencia = hip["referencia"] if hip else (opc.referencia_is or 0.0)
    temperatura = hip["temperatura"] if hip else (opc.temperatura or analisis.TEMPERATURA_AMBIENTE)
    fases, reales = construir_fases(m, hip, materiales, escala, referencia, temperatura)
    velocidad = escala * v + referencia   # la línea en el valor medido x está en k·x + δ

    # Sitios y capas. El espesor inicial de cada fase, proporcional a su área dividida por su
    # densidad de núcleos resonantes y su factor de Lamb-Mössbauer (absorbente delgado)
    capas = []
    for j, fase in enumerate(fases):
        area_fase = sum(m.fracciones[i] for i in fase["componentes"])
        sitios = []
        for i in fase["componentes"]:
            peso = m.fracciones[i] / area_fase if area_fase > 0 else 1.0
            sitios.append(sitio_nexus(m.tipos[i], reales[i], peso, f"fase{j + 1} c{i + 1}"))
        # Los pesos entre los sitios de un material quedan fijos (los del ajuste rápido): Nexus los
        # normaliza y, libres, uno puede crecer sin límite y anular a los demás
        mat = fase["material"]
        mat.hyperfine_sites = sitios
        f_lm = mat.lamb_moessbauer.value if mat.lamb_moessbauer is not None else 0.8
        relativo = max(area_fase, 1e-3) / (mat.isotope_number_density * max(f_lm, 0.05)) * 1e29
        capa = nx.Layer(material=mat, thickness=ESPESOR_INICIAL * relativo, id=f"fase{j + 1}")
        capa.thickness.fit = True
        capa.thickness.min = 0.1
        capa.thickness.max = 1e6
        capa.thickness.id = f"fase{j + 1} espesor"
        capas.append(capa)
        fase["capa"], fase["sitios"] = capas[-1], sitios

    # Escalar los espesores para que la absorción total se parezca a la de los datos
    observada = 1 - np.min(np.convolve(y, np.ones(5) / 5, mode="same")[2:-2]) / np.percentile(y, 95)
    for _ in range(3):
        t = calcular(capas, velocidad)
        calculada = 1 - t.min() / t.max()
        if calculada <= 0:
            break
        factor = float(np.clip(observada / calculada, 0.05, 20))
        for c in capas:
            c.thickness.value = c.thickness.value * factor
        if abs(factor - 1) < 0.05:
            break

    espectro = nx.MoessbauerSpectrum(experiment=nx.Experiment(beam=nx.Beam(polarization=0),
                                                              objects=[nx.Sample(layers=capas)],
                                                              isotope=isotopo_nexus()),
                                     velocity=velocidad, intensity_data=y)
    ajuste = nx.Fit(measurements=[espectro])
    ajuste.options.file_output = False
    ajuste.options.output = False
    inicio = time.perf_counter()
    ajuste.Evaluate()
    duracion = time.perf_counter() - inicio

    errores = {}
    for var, err in zip(list(ajuste.fit_variables), list(ajuste.fit_parameter_errors)):
        errores[getattr(var, "id", "")] = float(np.ravel(err)[0])
    curva = np.array(espectro.result, dtype=float)
    n_param = len(errores)
    chi2 = float(np.sum(((y - curva) / sigma) ** 2))
    fondo = float(np.max(curva))

    # Fracción del elemento (Fe, Sn...) en cada fase: núcleos resonantes por área / abundancia
    hierro = np.array([f["material"].isotope_number_density / max(f["material"].abundance.value, 1e-9)
                       * f["capa"].thickness.value for f in fases])
    sigma_hierro = np.array([h * errores.get(f"fase{j + 1} espesor", 0.0) / max(f["capa"].thickness.value, 1e-9)
                             for j, (h, f) in enumerate(zip(hierro, fases))])
    total = hierro.sum()
    fracciones = hierro / total
    # Propagación de errores del cociente h_i / Σh (espesores independientes)
    sigma_fracciones = np.sqrt([(sigma_hierro[i] * (total - hierro[i]) / total ** 2) ** 2
                                + sum((sigma_hierro[j] * hierro[i] / total ** 2) ** 2 for j in range(len(fases)) if j != i)
                                for i in range(len(fases))])

    # Curva de cada fase sola (su capa), normalizada a 1 fuera de las líneas
    curvas = []
    for f in fases:
        t = calcular([f["capa"]], velocidad)
        curvas.append(t / t.max())

    return {"velocidad": velocidad, "datos": y / fondo, "ajuste": curva / fondo, "curvas": curvas,
            "fases": fases, "fracciones": fracciones, "sigma_fracciones": sigma_fracciones,
            "errores": errores, "chi2_reducido": chi2 / max(len(y) - n_param, 1), "parametros": n_param,
            "duracion": duracion, "escala": escala, "referencia": referencia, "temperatura": temperatura}


def comando_refinar(args):

    inicio = time.perf_counter()
    opc, calibracion, carpeta = analisis.configurar(args)
    v, y, sigma, _ = analisis.preparar(args.archivo, calibracion)
    mejor, alternativas = analisis.descomponer(v, y, sigma, opc)
    modelos = [mejor] + alternativas
    if not 1 <= args.modelo <= len(modelos):
        raise SystemExit(f"refinar: no hay descomposición {args.modelo}")
    m = modelos[args.modelo - 1]
    materiales = analisis.leer_huellas(args.huellas, carpeta)
    analisis.incertidumbres(v, y, sigma, m, opc)
    usados = analisis.verificar(m, materiales, opc, args.isotopo)
    hip = None
    if args.hipotesis > 0:
        if args.hipotesis > len(m.hipotesis):
            raise SystemExit(f"refinar: no hay candidato {args.hipotesis}")
        hip = m.hipotesis[args.hipotesis - 1]
    if hip is None and (opc.escala_libre or opc.referencia_is is None):
        raise SystemExit("refinar: sin candidato, la escala de velocidad o la referencia del IS no se conocen")
    r = refinar(v, y, sigma, m, hip, usados, opc)

    columnas = [r["velocidad"], r["datos"], r["ajuste"]] + r["curvas"]
    nombres = ["velocidad", "datos", "ajuste"] + [f"fase{j + 1}" for j in range(len(r["fases"]))]
    np.savetxt(args.salida_datos, np.column_stack(columnas), fmt="%.8g", header=" ".join(nombres), comments="")

    def valor(var, decimales):
        return f"{var.value:.{decimales}f};{r['errores'].get(var.id, 0.0):.{decimales}f}" if var.fit else f"{var.value:.{decimales}f};"

    with open(args.salida_informe, "w", encoding="utf-8") as f:
        # refinado=χ² reducido;parámetros ajustados;segundos del ajuste;escala;referencia;temperatura
        f.write(f"refinado={r['chi2_reducido']:.4f};{r['parametros']};{r['duracion']:.2f};"
                f"{r['escala']:.5f};{r['referencia']:.4f};{r['temperatura']:.1f}\n")
        # fase=nombre;material_nexus;fracción de Fe;σ;espesor (nm);σ;composición fiable (si/no);f de Lamb-Mössbauer
        # sitio=fase (desde 1);componente (desde 1);tipo;IS;σ;QS;σ;B;σ;ensanchamiento;σ;peso
        for j, (fase, fr, sfr) in enumerate(zip(r["fases"], r["fracciones"], r["sigma_fracciones"]), start=1):
            mat = fase["material"]
            f_lm = mat.lamb_moessbauer.value if mat.lamb_moessbauer is not None else float("nan")
            f.write(f"fase={fase['nombre']};{fase['nexus']};{fr:.4f};{sfr:.4f};{valor(fase['capa'].thickness, 1)};"
                    f"{'si' if fase['fiable'] else 'no'};{f_lm:.3f}\n")
            for i, h in zip(fase["componentes"], fase["sitios"]):
                tipo = m.tipos[i]
                b = analisis.base(tipo)
                # El QS del doblete en valor absoluto (su signo solo codifica la textura)
                qs = valor(h.quadrupole, 4).lstrip("-") if b == "doblete" else valor(h.quadrupole, 4) if b == "sextete" else ";"
                campo = valor(h.magnetic_field, 3) if b == "sextete" else ";"
                f.write(f"sitio={j};{i + 1};{tipo};{valor(h.isomer, 4)};{qs};{campo};{valor(h.broadening, 3)};"
                        f"{h.weight.value:.4f}\n")
    print(f"Refinamiento con Nexus: χ² reducido {r['chi2_reducido']:.3f}, {r['parametros']} parámetros, "
          f"ajuste {r['duracion']:.1f} s, total {time.perf_counter() - inicio:.1f} s")
