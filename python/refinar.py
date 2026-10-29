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


def abundancia_natural(iso):
    """Abundancia natural del isótopo (0 a 1). Nexus 2.0 la da en el isótopo; Nexus 1.2 (el de
    Windows) no, pero sí en los materiales de su biblioteca: se toma la del elemento puro (el
    material con el nombre del elemento, p. ej. «Fe» o «Sn»)."""
    import nexus as nx

    if hasattr(iso, "natural_abundance"):
        return iso.natural_abundance
    elemento = iso.element
    material = getattr(nx.lib.material, elemento, None)
    if material is None:
        raise AttributeError(f"no se conoce la abundancia natural de {elemento}")
    return material.abundance.value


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
                           isotope=iso, abundance=abundancia_natural(iso), lamb_moessbauer=f), True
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


def discrepancia_huellas(m, hip, materiales, fases, errores, temperatura):
    """
    χ² entre los parámetros refinados de los sitios identificados y los de sus huellas (a la
    temperatura de la medida), con la incertidumbre del refinamiento y la de la huella, como en
    la verificación. Sin él, comparar candidatos no tendría sentido: el refinamiento mueve los
    parámetros libremente y cualquier material acabaría ajustando igual.
    """
    if hip is None:
        return 0.0
    por_nombre = {mat["nombre"]: mat for mat in materiales}
    total = 0.0
    for fase in fases:
        mat = por_nombre.get(fase["nombre"])
        if mat is None:
            continue
        sitios = analisis.sitios_a_temperatura(mat, temperatura) or mat["sitios"]
        for i, h in zip(fase["componentes"], fase["sitios"]):
            k = hip["asignacion"][i][1] - 1
            tipo = m.tipos[i]
            c = {"is": h.isomer.value, "qs": abs(h.quadrupole.value) if analisis.base(tipo) == "doblete" else h.quadrupole.value,
                 "campo": h.magnetic_field.value}
            s = {"is": errores.get(h.isomer.id, 0.0), "qs": errores.get(h.quadrupole.id, 0.0),
                 "campo": errores.get(h.magnetic_field.id, 0.0)}
            filas = analisis.filas(tipo, c, s, sitios[k])
            if filas:
                o, so, r, sh, _, _ = np.array(filas, dtype=float).T
                total += float(np.sum((o - r) ** 2 / (so ** 2 + sh ** 2)))
    return total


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

    chi2_huella = discrepancia_huellas(m, hip, materiales, fases, errores, temperatura)

    # Curva de cada fase sola (su capa), normalizada a 1 fuera de las líneas
    curvas = []
    for f in fases:
        t = calcular([f["capa"]], velocidad)
        curvas.append(t / t.max())

    return {"velocidad": velocidad, "datos": y / fondo, "ajuste": curva / fondo, "curvas": curvas,
            "fases": fases, "fracciones": fracciones, "sigma_fracciones": sigma_fracciones,
            "errores": errores, "chi2": chi2, "chi2_huella": chi2_huella,
            "bic": chi2 + chi2_huella + n_param * np.log(len(y)),
            "chi2_reducido": chi2 / max(len(y) - n_param, 1), "parametros": n_param,
            "duracion": duracion, "escala": escala, "referencia": referencia, "temperatura": temperatura,
            "sigma": sigma, "fondo": fondo, "scaling": espectro.scaling.value, "background": espectro.background.value}


def preparar_modelo(args):
    """Repite la verificación con los mismos argumentos (es determinista) y devuelve los datos,
    la descomposición elegida (--modelo) ya comparada con la biblioteca y las opciones."""
    opc, calibracion, carpeta = analisis.configurar(args)
    v, y, sigma, _ = analisis.preparar(args.archivo, calibracion)
    mejor, alternativas = analisis.descomponer(v, y, sigma, opc)
    modelos = [mejor] + alternativas
    if not 1 <= args.modelo <= len(modelos):
        raise SystemExit(f"no hay descomposición {args.modelo}")
    m = modelos[args.modelo - 1]
    materiales = analisis.leer_huellas(args.huellas, carpeta)
    analisis.incertidumbres(v, y, sigma, m, opc)
    usados = analisis.verificar(m, materiales, opc, args.isotopo)
    return v, y, sigma, m, usados, opc


def columnas_refinamiento(r, sufijo=""):
    """Columnas de la tabla de datos de un refinamiento (con sufijo, para varios candidatos)."""
    columnas = [r["velocidad"], r["datos"], r["ajuste"]] + r["curvas"]
    nombres = [f"velocidad{sufijo}", f"datos{sufijo}", f"ajuste{sufijo}"] + \
              [f"fase{j + 1}{sufijo}" for j in range(len(r["fases"]))]
    return columnas, nombres


def escribir_refinamiento(f, r, m, prefijo=""):
    """Líneas del informe de un refinamiento; con prefijo ("h;"), las de un candidato de la comparación."""
    def valor(var, decimales):
        return f"{var.value:.{decimales}f};{r['errores'].get(var.id, 0.0):.{decimales}f}" if var.fit else f"{var.value:.{decimales}f};"

    # refinado=χ² reducido;parámetros ajustados;segundos del ajuste;escala;referencia;temperatura
    f.write(f"refinado={prefijo}{r['chi2_reducido']:.4f};{r['parametros']};{r['duracion']:.2f};"
            f"{r['escala']:.5f};{r['referencia']:.4f};{r['temperatura']:.1f}\n")
    # fase=nombre;material_nexus;fracción;σ;espesor (nm);σ;composición fiable (si/no);f de Lamb-Mössbauer
    # sitio=fase (desde 1);componente (desde 1);tipo;IS;σ;QS;σ;B;σ;ensanchamiento;σ;peso
    for j, (fase, fr, sfr) in enumerate(zip(r["fases"], r["fracciones"], r["sigma_fracciones"]), start=1):
        mat = fase["material"]
        f_lm = mat.lamb_moessbauer.value if mat.lamb_moessbauer is not None else float("nan")
        f.write(f"fase={prefijo}{fase['nombre']};{fase['nexus']};{fr:.4f};{sfr:.4f};{valor(fase['capa'].thickness, 1)};"
                f"{'si' if fase['fiable'] else 'no'};{f_lm:.3f}\n")
        for i, h in zip(fase["componentes"], fase["sitios"]):
            tipo = m.tipos[i]
            b = analisis.base(tipo)
            # El QS del doblete en valor absoluto (su signo solo codifica la textura)
            qs = valor(h.quadrupole, 4).lstrip("-") if b == "doblete" else valor(h.quadrupole, 4) if b == "sextete" else ";"
            campo = valor(h.magnetic_field, 3) if b == "sextete" else ";"
            f.write(f"sitio={prefijo}{j};{i + 1};{tipo};{valor(h.isomer, 4)};{qs};{campo};{valor(h.broadening, 3)};"
                    f"{h.weight.value:.4f}\n")


def comando_refinar(args):
    inicio = time.perf_counter()
    v, y, sigma, m, usados, opc = preparar_modelo(args)
    hip = None
    if args.hipotesis > 0:
        if args.hipotesis > len(m.hipotesis):
            raise SystemExit(f"refinar: no hay candidato {args.hipotesis}")
        hip = m.hipotesis[args.hipotesis - 1]
    if hip is None and (opc.escala_libre or opc.referencia_is is None):
        raise SystemExit("refinar: sin candidato, la escala de velocidad o la referencia del IS no se conocen")
    r = refinar(v, y, sigma, m, hip, usados, opc)

    columnas, nombres = columnas_refinamiento(r)
    np.savetxt(args.salida_datos, np.column_stack(columnas), fmt="%.8g", header=" ".join(nombres), comments="")
    with open(args.salida_informe, "w", encoding="utf-8") as f:
        escribir_refinamiento(f, r, m)
    print(f"Refinamiento con Nexus: χ² reducido {r['chi2_reducido']:.3f}, {r['parametros']} parámetros, "
          f"ajuste {r['duracion']:.1f} s, total {time.perf_counter() - inicio:.1f} s")


def comparar(v, y, sigma, m, usados, opc, n):
    """
    Refina con Nexus los n candidatos más probables de m y los ordena: primero los que explican
    más componentes (como en la verificación: un candidato parcial deja los demás en capas sin
    identificar, con parámetros libres, y ajustaría igual de bien); entre ellos decide el BIC
    (χ² de los datos y de las huellas y número de parámetros). Devuelve [(h, hipótesis,
    refinamiento)] ordenados, su probabilidad relativa exp(-ΔBIC/2) normalizada (0 si explican
    menos), los componentes que explica el mejor y su BIC.
    """
    candidatos = m.hipotesis[:n]
    if not candidatos:
        raise SystemExit("comparar: ningún material de la biblioteca encaja: no hay candidatos que comparar")
    resultados = []
    for h, hip in enumerate(candidatos, start=1):
        try:
            resultados.append((h, hip, refinar(v, y, sigma, m, hip, usados, opc)))
        except Exception as e:   # un candidato que Nexus no puede construir no impide comparar los demás
            print(f"Candidato {h} ({' + '.join(hip['materiales'])}) sin refinar: {e}")
    if not resultados:
        raise SystemExit("comparar: no se pudo refinar ningún candidato")
    resultados.sort(key=lambda t: (-t[1]["explicados"], t[2]["bic"]))
    maximo = resultados[0][1]["explicados"]
    bic_min = min(r["bic"] for _, hip, r in resultados if hip["explicados"] == maximo)
    pesos = np.array([np.exp(-(r["bic"] - bic_min) / 2) if hip["explicados"] == maximo else 0.0
                      for _, hip, r in resultados])
    return resultados, pesos / pesos.sum(), maximo, bic_min


def comando_comparar(args):
    """
    Paso final de la verificación: refina con Nexus los N candidatos más probables del ajuste
    rápido y los ordena por el BIC del ajuste completo. La aproximación de absorbente delgado
    puede dejar empatados candidatos que el cálculo completo (saturación, factores de
    Lamb-Mössbauer, forma de las líneas) distingue. La probabilidad relativa de cada uno es
    exp(-ΔBIC/2), normalizada.
    """
    inicio = time.perf_counter()
    v, y, sigma, m, usados, opc = preparar_modelo(args)
    resultados, pesos, maximo, bic_min = comparar(v, y, sigma, m, usados, opc, args.candidatos)

    columnas, nombres = [], []
    for h, _, r in resultados:
        c, n = columnas_refinamiento(r, str(h))
        columnas += c
        nombres += n
    np.savetxt(args.salida_datos, np.column_stack(columnas), fmt="%.8g", header=" ".join(nombres), comments="")
    with open(args.salida_informe, "w", encoding="utf-8") as f:
        # candidato=h;materiales (separados por +);χ² reducido;parámetros;ΔBIC;probabilidad relativa;
        #   χ² de las huellas;componentes explicados  (ΔBIC vacío si explica menos componentes que el mejor)
        for (h, hip, r), peso in zip(resultados, pesos):
            delta = f"{r['bic'] - bic_min:.2f}" if hip["explicados"] == maximo else ""
            f.write(f"candidato={h};{'+'.join(hip['materiales'])};{r['chi2_reducido']:.4f};{r['parametros']};"
                    f"{delta};{peso:.4f};{r['chi2_huella']:.2f};{hip['explicados']}\n")
            escribir_refinamiento(f, r, m, f"{h};")
    mejor = resultados[int(np.argmax(pesos))]
    print(f"Comparación con Nexus: {len(resultados)} candidato(s), el mejor {' + '.join(mejor[1]['materiales'])} "
          f"({max(pesos):.0%}), {time.perf_counter() - inicio:.1f} s")
