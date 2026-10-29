# editor.py
# Editor de componentes de un espectro calibrado (subcomando "editor" de moss_engine).
#
# Es un proceso permanente: Java lo arranca una vez tras calibrar y le pide espectros mientras el
# usuario mueve los controles de una componente. Calcular un espectro con Nexus tarda ~1 ms; lo
# lento es arrancar Python e importar Nexus, así que el proceso se queda abierto con el espectro,
# la descomposición y el refinamiento cargados.
#
# Protocolo (UTF-8, una petición por línea; cada respuesta acaba en una línea "fin"):
#   cargar <modelo> <hipotesis>    refina con Nexus el candidato (0 = ninguno) y responde el estado
#   calcular <c1> <c2> ...         recalcula con los parámetros de cada componente y responde las curvas
#   ajustar <libres> <c1> <c2> ... ajusta con Nexus los parámetros libres y responde el estado
#   anadir <tipo> <is> <qs> <campo> <c1> ... <cn>
#                                  añade una componente (singlete, doblete, sextete o *_dist) en una
#                                  fase nueva de material genérico y responde el estado
#   quitar <i> <c1> ... <cn>       quita la componente i (desde 0), solo si se añadió con "anadir"
#   restaurar                      vuelve al refinamiento del último candidato cargado (sin las añadidas)
#   salir
# Cada componente va como "clave=valor,clave=valor..." (ver CLAVES) en el orden de la descomposición;
# <libres> es "i:clave,i:clave..." (componente desde 0) o "-".
# Si algo falla, la respuesta es "error=<mensaje>" seguida de "fin".
import os
import sys
import traceback

import numpy as np

import analisis
import refinar

PUNTOS_DISTRIBUCION = refinar.PUNTOS_DISTRIBUCION
# Parámetros de Nexus de una componente. espesor y f son de su fase: se toman de la primera
# componente de cada fase
CLAVES = ("is", "qs", "campo", "theta", "beta", "iso", "eta", "ens", "sigma", "espesor", "f")
# Los que se pueden dejar libres en "ajustar", con su intervalo alrededor del valor actual
AJUSTABLES = {
    "is": lambda x: (x - 1.0, x + 1.0),
    "qs": lambda x: (x - 1.5, x + 1.5),
    "campo": lambda x: (max(0.0, 0.5 * x), max(1.5 * x, 5.0)),
    "eta": lambda x: (0.0, 1.0),
    "ens": lambda x: (0.5, max(3 * x, 5.0)),
    "espesor": lambda x: (0.1, 1e6),
}
TIPOS = ("singlete", "doblete", "sextete", "doblete_dist", "sextete_dist")
# Anchura inicial de la distribución de una componente añadida: en mm/s (QS) o en T (campo)
SIGMA_ANADIDA = {"doblete_dist": 0.2, "sextete_dist": 2.0}
# Espesor inicial de la fase de una componente añadida, respecto a la mediana de las demás fases
ESPESOR_ANADIDA = 0.25


class Editor:
    def __init__(self, args, salida):
        self.args = args
        self.salida = salida
        self.opc, calibracion, carpeta = analisis.configurar(args)
        self.v, self.y, self.sigma, _ = analisis.preparar(args.archivo, calibracion)
        mejor, alternativas = analisis.descomponer(self.v, self.y, self.sigma, self.opc)
        self.modelos = [mejor] + alternativas
        self.materiales = analisis.leer_huellas(args.huellas, carpeta)
        self.verificados = {}   # modelo (desde 1) → materiales usados en la verificación
        self.base = None

    # ------------------------------------------------------------ Peticiones

    def cargar(self, modelo, hipotesis):
        if not 1 <= modelo <= len(self.modelos):
            raise ValueError(f"no hay descomposición {modelo}")
        m = self.modelos[modelo - 1]
        if modelo not in self.verificados:
            analisis.incertidumbres(self.v, self.y, self.sigma, m, self.opc)
            self.verificados[modelo] = analisis.verificar(m, self.materiales, self.opc, self.args.isotopo)
        hip = None
        if hipotesis > 0:
            if hipotesis > len(m.hipotesis):
                raise ValueError(f"no hay candidato {hipotesis}")
            hip = m.hipotesis[hipotesis - 1]
        if hip is None and (self.opc.escala_libre or self.opc.referencia_is is None):
            raise ValueError("sin candidato, la escala de velocidad o la referencia del IS no se conocen")
        r = refinar.refinar(self.v, self.y, self.sigma, m, hip, self.verificados[modelo], self.opc)

        # Lo que no cambia al editar: los materiales de cada fase, el tipo y el peso de cada
        # componente en su fase, y la escala y el fondo del ajuste (Nexus: S·T + B)
        _, comps = analisis.desempaquetar(m.x, m.tipos)
        fase_de, peso, estado = {}, {}, {}
        for j, fase in enumerate(r["fases"]):
            for i, h in zip(fase["componentes"], fase["sitios"]):
                fase_de[i], peso[i] = j, h.weight.value
                c = comps[i]
                sigma_dist = c.get("sigma_campo", c.get("sigma_qs", 0.0)) * r["escala"]
                estado[i] = {"is": h.isomer.value, "qs": h.quadrupole.value, "campo": h.magnetic_field.value,
                             "theta": h.magnetic_theta.value, "beta": h.quadrupole_beta.value,
                             "iso": 1.0 if h.isotropic else 0.0, "eta": h.quadrupole_asymmetry.value,
                             "ens": h.broadening.value, "sigma": float(sigma_dist),
                             "espesor": fase["capa"].thickness.value, "f": lamb(fase["material"])}
        self.base = {"modelo": m, "tipos": list(m.tipos), "fases": r["fases"], "fase_de": fase_de, "peso": peso,
                     "velocidad": r["velocidad"], "scaling": r["scaling"], "background": r["background"],
                     "fondo": r["fondo"], "parametros": r["parametros"], "r": r}
        self.estado = [estado[i] for i in range(len(m.tipos))]
        self.inicial = ([dict(p) for p in self.estado], r["scaling"], r["background"])
        self.originales = (len(m.tipos), len(r["fases"]))
        self.escribir_estado({})

    def restaurar(self):
        if self.base is None:
            raise ValueError("no hay ningún modelo cargado")
        estado, self.base["scaling"], self.base["background"] = self.inicial
        # Sin las componentes añadidas (cada una es la última de su fase propia, al final)
        n, nf = self.originales
        b = self.base
        del b["tipos"][n:], b["fases"][nf:]
        for i in list(b["fase_de"]):
            if i >= n:
                del b["fase_de"][i], b["peso"][i]
        self.estado = [dict(p) for p in estado]
        self.escribir_estado({})

    def anadir(self, tipo, valores, tokens):
        """Una componente nueva en una fase propia con el material genérico (como las sin
        identificar del refinamiento): así su cantidad sale de su espesor y no cambia los pesos
        de las demás."""
        import nexus as nx

        if tipo not in TIPOS:
            raise ValueError(f"tipo de componente desconocido «{tipo}»")
        self.estado = self.leer_componentes(tokens)
        b = self.base
        isomer, qs, campo = (float(x) for x in valores)
        base = tipo.replace("_dist", "")
        material = nx.Material.Template(getattr(nx.lib.material, refinar.material_generico()))
        material.hyperfine_sites = []
        i, j = len(b["tipos"]), len(b["fases"])
        numero = i - self.originales[0] + 1
        b["fases"].append({"nombre": f"añadida ({numero})", "nexus": "-", "material": material, "fiable": False,
                           "componentes": [i]})
        b["tipos"].append(tipo)
        b["fase_de"][i], b["peso"][i] = j, 1.0
        espesores = [self.estado[k]["espesor"] for k in range(i)]
        self.estado.append({"is": isomer, "qs": qs if base != "singlete" else 0.0,
                            "campo": max(campo, 0.0) if base == "sextete" else 0.0, "theta": 0.0, "beta": 0.0,
                            "iso": 1.0, "eta": 0.0,
                            "ens": float(np.median([p["ens"] for p in self.estado])) if self.estado else 1.0,
                            "sigma": SIGMA_ANADIDA.get(tipo, 0.0),
                            "espesor": ESPESOR_ANADIDA * float(np.median(espesores)) if espesores else 100.0,
                            "f": lamb(material)})
        # La capa nueva absorbe también fuera de resonancia (absorción electrónica): la escala se
        # corrige para que la línea base no baje al añadirla
        b["scaling"] /= self.transmision_fuera(i)
        self.escribir_estado({})

    def quitar(self, i, tokens):
        if not self.originales[0] <= i < len(self.base["tipos"]):
            raise ValueError("solo se pueden quitar las componentes añadidas")
        self.estado = self.leer_componentes(tokens)
        b = self.base
        b["scaling"] *= self.transmision_fuera(i)
        j = b["fase_de"][i]
        del b["tipos"][i], b["fases"][j], self.estado[i]
        # Las de después bajan un puesto (y su fase también: cada añadida tiene la suya)
        fase_de, peso = {}, {}
        for k in sorted(b["fase_de"]):
            if k == i:
                continue
            nuevo = k - 1 if k > i else k
            fase_de[nuevo] = b["fase_de"][k] - 1 if b["fase_de"][k] > j else b["fase_de"][k]
            peso[nuevo] = b["peso"][k]
        b["fase_de"], b["peso"] = fase_de, peso
        for k in range(self.originales[0], len(b["tipos"])):
            b["fases"][b["fase_de"][k]]["componentes"] = [k]
        self.escribir_estado({})

    def calcular(self, tokens):
        self.estado = self.leer_componentes(tokens)
        self.escribir_curvas()

    def ajustar(self, libres, tokens):
        import nexus as nx

        self.estado = self.leer_componentes(tokens)
        pedidos = []
        if libres != "-":
            for t in libres.split(","):
                i, clave = t.split(":")
                if clave not in AJUSTABLES:
                    raise ValueError(f"«{clave}» no se puede ajustar")
                pedidos.append((int(i), clave))
        if not pedidos:
            raise ValueError("no hay parámetros libres")
        capas, sitios = self.construir()
        variables = {}
        for i, clave in pedidos:
            j = self.base["fase_de"][i]
            var = capas[j].thickness if clave == "espesor" else getattr(sitios[i], NEXUS[clave])
            if id(var) in {id(v) for v, _ in variables.values()}:
                continue   # el espesor de una fase pedido por dos de sus componentes
            var.fit = True
            var.min, var.max = AJUSTABLES[clave](var.value)
            var.id = f"c{i} {clave}"
            variables[var.id] = (var, (i, clave))
        espectro = nx.MoessbauerSpectrum(experiment=self.experimento(capas), velocity=self.base["velocidad"],
                                         intensity_data=self.y)
        espectro.scaling.value = self.base["scaling"]
        espectro.background.value = self.base["background"]
        ajuste = nx.Fit(measurements=[espectro])
        ajuste.options.file_output = False
        ajuste.options.output = False
        ajuste.Evaluate()
        errores = {}
        for var, err in zip(list(ajuste.fit_variables), list(ajuste.fit_parameter_errors)):
            errores[getattr(var, "id", "")] = float(np.ravel(err)[0])
        self.base["scaling"], self.base["background"] = espectro.scaling.value, espectro.background.value
        for ident, (var, (i, clave)) in variables.items():
            if clave == "espesor":
                for k, j in self.base["fase_de"].items():
                    if j == self.base["fase_de"][i]:
                        self.estado[k]["espesor"] = var.value
            else:
                self.estado[i][clave] = var.value
        self.escribir_estado({f"{i}:{c}": errores.get(ident, float("nan")) for ident, (_, (i, c)) in variables.items()})

    # ------------------------------------------------------------ Modelo

    def leer_componentes(self, tokens):
        if self.base is None:
            raise ValueError("no hay ningún modelo cargado")
        if len(tokens) != len(self.base["tipos"]):
            raise ValueError(f"se esperaban {len(self.base['tipos'])} componentes y llegaron {len(tokens)}")
        estado = []
        for t in tokens:
            p = dict(self.estado[len(estado)])
            for par in t.split(","):
                clave, valor = par.split("=")
                if clave not in CLAVES:
                    raise ValueError(f"parámetro desconocido «{clave}»")
                p[clave] = float(valor)
            estado.append(p)
        return estado

    def sitio(self, i, peso):
        import nexus as nx

        p, tipo = self.estado[i], self.base["tipos"][i]
        h = nx.Hyperfine(id=f"c{i}", weight=peso, isomer=p["is"], quadrupole=p["qs"], magnetic_field=max(p["campo"], 0.0),
                         magnetic_theta=p["theta"], quadrupole_beta=p["beta"], quadrupole_asymmetry=p["eta"],
                         isotropic=p["iso"] > 0.5, broadening=max(p["ens"], 0.01))
        if p["sigma"] > 1e-4:
            dist = nx.lib.distribution.Gaussian(PUNTOS_DISTRIBUCION, 2.3548 * p["sigma"])
            if tipo == "sextete_dist":
                h.SetMagneticFieldDistribution(dist)
            elif tipo == "doblete_dist":
                h.SetQuadrupoleDistribution(dist)
        return h

    def construir(self):
        """Capas de Nexus (una por fase) con el estado actual, y el sitio de cada componente."""
        import nexus as nx

        capas, sitios = [], {}
        for j, fase in enumerate(self.base["fases"]):
            indices = [i for i, k in sorted(self.base["fase_de"].items()) if k == j]
            mat = fase["material"]
            mat.hyperfine_sites = [sitios.setdefault(i, self.sitio(i, self.base["peso"][i])) for i in indices]
            mat.lamb_moessbauer = float(np.clip(self.estado[indices[0]]["f"], 1e-4, 1.0))
            capas.append(nx.Layer(material=mat, thickness=max(self.estado[indices[0]]["espesor"], 0.01)))
        return capas, sitios

    def transmision_fuera(self, i):
        """Transmisión, lejos de las líneas, de la capa de la componente añadida i (sola en su fase)."""
        import nexus as nx

        mat = nx.Material.Template(self.base["fases"][self.base["fase_de"][i]]["material"])
        mat.hyperfine_sites = [self.sitio(i, 1.0)]
        capa = nx.Layer(material=mat, thickness=max(self.estado[i]["espesor"], 0.01))
        return float(refinar.calcular([capa], np.array([-1000.0, 1000.0])).max())

    def experimento(self, capas):
        import nexus as nx
        return nx.Experiment(beam=nx.Beam(polarization=0), objects=[nx.Sample(layers=capas)],
                             isotope=refinar.isotopo_nexus())

    def curvas(self):
        """Transmisión del modelo (con la escala y el fondo del ajuste, normalizada como los datos)
        y la de cada componente sola (su sitio en una capa con su parte del espesor de la fase)."""
        import nexus as nx

        b = self.base
        capas, _ = self.construir()
        t = refinar.calcular(capas, b["velocidad"])
        modelo = b["scaling"] * t + b["background"]
        solas = []
        for i in range(len(b["tipos"])):
            mat = nx.Material.Template(b["fases"][b["fase_de"][i]]["material"])
            mat.hyperfine_sites = [self.sitio(i, 1.0)]
            mat.lamb_moessbauer = float(np.clip(self.estado[i]["f"], 1e-4, 1.0))
            capa = nx.Layer(material=mat, thickness=max(self.estado[i]["espesor"] * b["peso"][i], 0.01))
            ti = refinar.calcular([capa], b["velocidad"])
            solas.append(ti / ti.max())
        chi2 = float(np.sum(((self.y - modelo) / self.sigma) ** 2)) / max(len(self.y) - b["parametros"], 1)
        return modelo / b["fondo"], solas, chi2

    # ------------------------------------------------------------ Respuestas

    def escribir_estado(self, errores):
        b, r = self.base, self.base["r"]
        f = self.salida
        f.write("estado\n")
        f.write(f"general={r['escala']:.6f};{r['referencia']:.6f};{r['temperatura']:.2f};{b['parametros']}\n")
        # fase=nombre;material de Nexus (o - si es genérico)
        for fase in b["fases"]:
            f.write(f"fase={fase['nombre']};{fase['nexus'] if fase['fiable'] else '-'}\n")
        # componente=tipo;fase (desde 0);peso;is;qs;campo;theta;beta;iso;eta;ens;sigma;espesor;f
        for i, p in enumerate(self.estado):
            f.write(f"componente={b['tipos'][i]};{b['fase_de'][i]};{b['peso'][i]:.6g};"
                    + ";".join(f"{p[c]:.6g}" for c in CLAVES) + "\n")
        # error_ajuste=componente (desde 0):clave;σ  (tras "ajustar")
        for clave, valor in errores.items():
            f.write(f"error_ajuste={clave};{valor:.6g}\n")
        f.write("velocidad=" + lista(b["velocidad"]) + "\n")
        f.write("datos=" + lista(self.y / b["fondo"]) + "\n")
        self.escribir_curvas()

    def escribir_curvas(self):
        modelo, solas, chi2 = self.curvas()
        f = self.salida
        f.write(f"chi2={chi2:.5f}\n")
        f.write("ajuste=" + lista(modelo) + "\n")
        for s in solas:
            f.write("curva=" + lista(s) + "\n")


# Nombre del atributo de nx.Hyperfine de cada clave ajustable
NEXUS = {"is": "isomer", "qs": "quadrupole", "campo": "magnetic_field", "eta": "quadrupole_asymmetry",
         "ens": "broadening"}


def lamb(material):
    return material.lamb_moessbauer.value if material.lamb_moessbauer is not None else 0.8


def lista(valores):
    return ",".join(f"{x:.7g}" for x in np.asarray(valores, dtype=float))


def comando_editor(args):
    # El protocolo va por la salida estándar original; todo lo demás (los mensajes de Nexus, que
    # escribe también desde C++) se desvía a la salida de errores para no mezclarse con él
    salida = os.fdopen(os.dup(1), "w", encoding="utf-8", buffering=1)
    sys.stdout.flush()
    os.dup2(2, 1)
    sys.stdout = sys.stderr
    entrada = open(sys.stdin.fileno(), "r", encoding="utf-8", closefd=False)

    try:
        editor = Editor(args, salida)
        salida.write("listo\nfin\n")
    except (Exception, SystemExit) as e:
        salida.write(f"error={mensaje(e)}\nfin\n")
        return
    salida.flush()
    for linea in entrada:
        partes = linea.split()
        if not partes:
            continue
        orden, resto = partes[0], partes[1:]
        if orden == "salir":
            break
        try:
            if orden == "cargar":
                editor.cargar(int(resto[0]), int(resto[1]))
            elif orden == "calcular":
                editor.calcular(resto)
            elif orden == "anadir":
                editor.anadir(resto[0], resto[1:4], resto[4:])
            elif orden == "quitar":
                editor.quitar(int(resto[0]), resto[1:])
            elif orden == "restaurar":
                editor.restaurar()
            elif orden == "ajustar":
                editor.ajustar(resto[0], resto[1:])
            else:
                raise ValueError(f"orden desconocida «{orden}»")
        except (Exception, SystemExit) as e:
            traceback.print_exc()
            salida.write(f"error={mensaje(e)}\n")
        salida.write("fin\n")
        salida.flush()


def mensaje(e):
    return " ".join(str(e).split()) or type(e).__name__
