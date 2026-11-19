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
#   restringir <reglas> <c1> ... <cn>
#                                  liga parámetros entre componentes (Mod Simple, como en Recoil) y
#                                  responde el estado; las reglas valen hasta la próxima "restringir"
#   salir
# Cada componente va como "clave=valor,clave=valor..." (ver CLAVES) en el orden de la descomposición;
# <libres> es "i:clave,i:clave..." (componente desde 0) o "-".
# <reglas> es "j:clave=i*k+c;..." (componente desde 0; p. ej. "1:ens=0*1+0" o "2:is=0*1-0.15") o "-":
# el parámetro clave de la componente j vale k veces el de la componente i más c, al recalcular y al
# ajustar (el de j deja de poder ajustarse; el de i, libre, arrastra al de j). Un parámetro ligado no
# puede servir de referencia a otro, así que no hay cadenas ni ciclos.
#
# Acoplamientos (Mod Simple, como en Recoil): en una componente con distribución, d1 acopla el IS al
# parámetro distribuido, IS = IS medio + d1·(QS − QS medio) en un doblete_dist (adimensional) o
# IS medio + d1·(B − B medio) en un sextete_dist (mm/s por T); e1 acopla del mismo modo el
# desplazamiento cuadrupolar ε (qs) al campo en un sextete_dist. Con d1 o e1 distintos de 0, la
# distribución se calcula como sitios discretos con los mismos puntos y pesos que la gaussiana de
# Nexus: con d1 = e1 = 0 el espectro es idéntico.
# Si algo falla, la respuesta es "error=<mensaje>" seguida de "fin".
import os
import re
import sys
import traceback

import numpy as np

import analisis
import refinar

PUNTOS_DISTRIBUCION = refinar.PUNTOS_DISTRIBUCION
# Parámetros de Nexus de una componente. espesor y f son de su fase: se toman de la primera
# componente de cada fase
CLAVES = ("is", "qs", "campo", "theta", "beta", "iso", "eta", "ens", "sigma", "espesor", "f", "d1", "e1")
# Los que se pueden dejar libres en "ajustar", con su intervalo alrededor del valor actual
AJUSTABLES = {
    "is": lambda x: (x - 1.0, x + 1.0),
    "qs": lambda x: (x - 1.5, x + 1.5),
    "campo": lambda x: (max(0.0, 0.5 * x), max(1.5 * x, 5.0)),
    "eta": lambda x: (0.0, 1.0),
    "ens": lambda x: (0.5, max(3 * x, 5.0)),
    "espesor": lambda x: (0.1, 1e6),
    "sigma": lambda x: (0.0, max(3 * x, 1.0)),
    "d1": lambda x: (x - 1.0, x + 1.0),     # doblete_dist: mm/s de IS por mm/s de QS
    "e1": lambda x: (x - 0.1, x + 0.1),     # mm/s de ε por T
}
# d1 de un sextete_dist va en mm/s por T: su intervalo es el de e1
AJUSTABLES_SEXTETE = {"d1": AJUSTABLES["e1"]}
# Los que se pueden ligar entre componentes (Mod Simple)
LIGABLES = ("is", "qs", "campo", "eta", "ens", "sigma", "d1", "e1")
NUMERO = r"(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?"
REGLA = re.compile(rf"^(\d+):(\w+)=(\d+)\*([-+]?{NUMERO})([-+]{NUMERO})$")
# Un sigma menor que este es una componente sin distribución
SIGMA_MINIMO = 1e-4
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
        self.reglas = []        # (j, clave, i, k, c): clave de j = k · clave de i + c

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
                             "espesor": fase["capa"].thickness.value, "f": lamb(fase["material"]),
                             "d1": 0.0, "e1": 0.0}
        self.base = {"modelo": m, "tipos": list(m.tipos), "fases": r["fases"], "fase_de": fase_de, "peso": peso,
                     "velocidad": r["velocidad"], "scaling": r["scaling"], "background": r["background"],
                     "fondo": r["fondo"], "parametros": r["parametros"], "r": r}
        self.estado = [estado[i] for i in range(len(m.tipos))]
        self.inicial = ([dict(p) for p in self.estado], r["scaling"], r["background"])
        self.originales = (len(m.tipos), len(r["fases"]))
        self.reglas = []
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
        # Las reglas de las componentes que quedan siguen valiendo
        self.reglas = [r for r in self.reglas if r[0] < n and r[2] < n]
        self.estado = [dict(p) for p in estado]
        self.aplicar(self.estado)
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
                            "f": lamb(material), "d1": 0.0, "e1": 0.0})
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
        # Fuera las reglas de la quitada; las de después bajan un puesto
        baja = lambda k: k - 1 if k > i else k
        self.reglas = [(baja(j), clave, baja(m), f, c) for j, clave, m, f, c in self.reglas if i not in (j, m)]
        self.escribir_estado({})

    def calcular(self, tokens):
        self.estado = self.leer_componentes(tokens)
        self.escribir_curvas()

    def ajustar(self, libres, tokens):
        import nexus as nx

        self.estado = self.leer_componentes(tokens)
        b = self.base
        ligados = {(j, clave): i for j, clave, i, _, _ in self.reglas}
        pedidos = []
        if libres != "-":
            for t in libres.split(","):
                i, clave = t.split(":")
                i = int(i)
                if clave not in AJUSTABLES:
                    raise ValueError(f"«{clave}» no se puede ajustar")
                if not 0 <= i < len(b["tipos"]):
                    raise ValueError(f"no hay componente {i + 1}")
                if (i, clave) in ligados:
                    raise ValueError(f"el parámetro {clave} de la componente {i + 1} está ligado al de la "
                                     f"componente {ligados[(i, clave)] + 1}: ajuste ese")
                if clave in ("sigma", "d1", "e1") and not admite(b["tipos"][i], clave):
                    raise ValueError(f"la componente {i + 1} ({b['tipos'][i]}) no tiene {clave}")
                pedidos.append((i, clave))
        if not pedidos:
            raise ValueError("no hay parámetros libres")
        # Una distribución libre que parte de cero: con una anchura pequeña para que haya qué ajustar
        for i, clave in pedidos:
            if clave == "sigma" and self.estado[i]["sigma"] <= SIGMA_MINIMO:
                self.estado[i]["sigma"] = 0.25 * SIGMA_ANADIDA[b["tipos"][i]]
        self.aplicar(self.estado)
        capas, variables, adjuntas = self.construir(set(pedidos))
        elegidas = {}
        for i, clave in pedidos:
            j = b["fase_de"][i]
            var = capas[j].thickness if clave == "espesor" else variables[i][clave]
            if id(var) in {id(v) for v, _ in elegidas.values()}:
                continue   # el espesor de una fase pedido por dos de sus componentes
            var.fit = True
            var.min, var.max = intervalo(clave, b["tipos"][i], var.value)
            var.id = f"c{i} {clave}"
            elegidas[var.id] = (var, (i, clave))
        # Las que no están en ningún objeto de Nexus (ni en un sitio ni son el espesor de una capa)
        en_objetos = adjuntas | {id(c.thickness) for c in capas}
        externas = [v for v, _ in elegidas.values() if id(v) not in en_objetos]
        espectro = nx.MoessbauerSpectrum(experiment=self.experimento(capas), velocity=b["velocidad"],
                                         intensity_data=self.y)
        espectro.scaling.value = b["scaling"]
        espectro.background.value = b["background"]
        ajuste = nx.Fit(measurements=[espectro], external_fit_variables=externas)
        ajuste.options.file_output = False
        ajuste.options.output = False
        ajuste.Evaluate()
        errores = {}
        for var, err in zip(list(ajuste.fit_variables), list(ajuste.fit_parameter_errors)):
            errores[getattr(var, "id", "")] = float(np.ravel(err)[0])
        b["scaling"], b["background"] = espectro.scaling.value, espectro.background.value
        for ident, (var, (i, clave)) in elegidas.items():
            if clave == "espesor":
                for k, j in b["fase_de"].items():
                    if j == b["fase_de"][i]:
                        self.estado[k]["espesor"] = var.value
            else:
                self.estado[i][clave] = var.value
        self.aplicar(self.estado)
        self.escribir_estado({f"{i}:{c}": errores.get(ident, float("nan")) for ident, (_, (i, c)) in elegidas.items()})

    def restringir(self, texto, tokens):
        reglas = self.leer_reglas(texto)
        anteriores = self.reglas
        self.reglas = reglas
        try:
            self.estado = self.leer_componentes(tokens)
        except Exception:
            self.reglas = anteriores
            raise
        self.escribir_estado({})

    # ------------------------------------------------------------ Modelo

    def leer_componentes(self, tokens):
        if self.base is None:
            raise ValueError("no hay ningún modelo cargado")
        if len(tokens) != len(self.base["tipos"]):
            raise ValueError(f"se esperaban {len(self.base['tipos'])} componentes y llegaron {len(tokens)}")
        estado = []
        for t in tokens:
            i = len(estado)
            p = dict(self.estado[i])
            for par in t.split(","):
                clave, valor = par.split("=")
                if clave not in CLAVES:
                    raise ValueError(f"parámetro desconocido «{clave}»")
                p[clave] = float(valor)
            for clave in ("d1", "e1"):
                if p[clave] != 0 and not admite(self.base["tipos"][i], clave):
                    raise ValueError(f"la componente {i + 1} ({self.base['tipos'][i]}) no tiene {clave}")
            estado.append(p)
        self.aplicar(estado)
        return estado

    def leer_reglas(self, texto):
        """'j:clave=i*k+c;...' → [(j, clave, i, k, c)], comprobadas contra las componentes actuales."""
        if self.base is None:
            raise ValueError("no hay ningún modelo cargado")
        tipos = self.base["tipos"]
        reglas, ligados = [], set()
        for t in ([] if texto == "-" else texto.split(";")):
            r = REGLA.match(t)
            if not r:
                raise ValueError(f"regla mal escrita «{t}» (se espera j:clave=i*k+c)")
            j, clave, i, k, c = int(r[1]), r[2], int(r[3]), float(r[4]), float(r[5])
            if clave not in LIGABLES:
                raise ValueError(f"«{clave}» no se puede ligar")
            for n in (j, i):
                if not 0 <= n < len(tipos):
                    raise ValueError(f"no hay componente {n + 1}")
                if not admite(tipos[n], clave):
                    raise ValueError(f"la componente {n + 1} ({tipos[n]}) no tiene {clave}")
            if j == i:
                raise ValueError(f"la componente {j + 1} no se puede ligar consigo misma")
            if (j, clave) in ligados:
                raise ValueError(f"el parámetro {clave} de la componente {j + 1} tiene dos reglas")
            ligados.add((j, clave))
            reglas.append((j, clave, i, k, c))
        for j, clave, i, _, _ in reglas:
            if (i, clave) in ligados:
                raise ValueError(f"el parámetro {clave} de la componente {i + 1} está ligado: no puede "
                                 f"servir de referencia al de la componente {j + 1}")
        return reglas

    def aplicar(self, estado):
        """Pone en estado los valores de los parámetros ligados (ninguno es referencia de otro)."""
        for j, clave, i, k, c in self.reglas:
            estado[j][clave] = k * estado[i][clave] + c

    def parametros(self, libres=frozenset()):
        """Una variable de Nexus por cada parámetro ligable no ligado de cada componente (las que
        se ajustan) y una función que da el valor de cada parámetro ligable, ligado o no: las
        variables de los sitios la usan como restricción de igualdad (Equality) para seguir a la
        suya durante el ajuste. libres: los (componente, clave) que se van a ajustar."""
        import nexus as nx

        n = len(self.base["tipos"])
        ligados = {(j, clave): (i, k, c) for j, clave, i, k, c in self.reglas}
        variables, lectores = [{} for _ in range(n)], [{} for _ in range(n)]
        for i in range(n):
            for clave in LIGABLES:
                if (i, clave) not in ligados:
                    var = nx.Var(float(self.estado[i][clave]), id=f"c{i} {clave}")
                    variables[i][clave] = var
                    lectores[i][clave] = lambda var=var: var.value
        for (j, clave), (i, k, c) in ligados.items():
            lectores[j][clave] = lambda m=lectores[i][clave], k=k, c=c: k * m() + c
        # Lo que se mueve en el ajuste: para decidir si hace falta la distribución o los sitios discretos
        moviles = set(libres) | {(j, clave) for (j, clave), (i, _, _) in ligados.items() if (i, clave) in libres}
        return variables, lectores, moviles

    def sitios(self, i, peso, variables, lectores, moviles, adjuntas):
        """Los sitios de Nexus de la componente i: uno (con su distribución, si la tiene) o, si
        está acoplada (d1, e1), uno por punto de la distribución. Los parámetros no ligados de un
        sitio único usan directamente su variable (se apunta en adjuntas); los demás, una variable
        con restricción de igualdad que sigue al parámetro (ligado, o de la distribución)."""
        import nexus as nx

        p, tipo = self.estado[i], self.base["tipos"][i]
        var, lee = variables[i], lectores[i]
        mueve = lambda clave: (i, clave) in moviles

        def sigue(f):
            return nx.Var(float(f()), equality=f)

        def enlazar(clave, minimo=None):
            if clave in var and minimo is None:
                adjuntas.add(id(var[clave]))
                return var[clave]
            f = lee[clave] if minimo is None else (lambda f=lee[clave], m=minimo: max(f(), m))
            return sigue(f)

        con_dist = tipo.endswith("_dist") and (lee["sigma"]() > SIGMA_MINIMO or mueve("sigma"))
        acoplada = con_dist and any(lee[c]() != 0 or mueve(c) for c in ("d1", "e1") if admite(tipo, c))
        comunes = dict(magnetic_theta=p["theta"], quadrupole_beta=p["beta"], isotropic=p["iso"] > 0.5)
        if not acoplada:
            h = nx.Hyperfine(id=f"c{i}", weight=peso, isomer=enlazar("is"), quadrupole=enlazar("qs"),
                             magnetic_field=enlazar("campo", 0.0), quadrupole_asymmetry=enlazar("eta"),
                             broadening=enlazar("ens", 0.01), **comunes)
            if con_dist:
                fwhm = sigue(lambda s=lee["sigma"]: 2.3548 * max(s(), 0.0))
                dist = nx.lib.distribution.Gaussian(PUNTOS_DISTRIBUCION, fwhm)
                if tipo == "sextete_dist":
                    h.SetMagneticFieldDistribution(dist)
                else:
                    h.SetQuadrupoleDistribution(dist)
            return [h]

        # Acoplada: sitios discretos en los puntos u·σ de la gaussiana de Nexus, con sus pesos
        u, w = puntos_gaussiana()
        sigma = lambda s=lee["sigma"]: max(s(), 0.0)
        resultado = []
        for k, (uk, wk) in enumerate(zip(u, w)):
            if tipo == "sextete_dist":
                campo = lambda uk=uk: max(lee["campo"]() + uk * sigma(), 0.0)
                qs = lambda uk=uk: lee["qs"]() + lee["e1"]() * uk * sigma()
            else:
                campo = lambda: max(lee["campo"](), 0.0)
                qs = lambda uk=uk: lee["qs"]() + uk * sigma()
            isomer = lambda uk=uk: lee["is"]() + lee["d1"]() * uk * sigma()
            resultado.append(nx.Hyperfine(id=f"c{i}.{k}", weight=peso * wk, isomer=sigue(isomer), quadrupole=sigue(qs),
                                          magnetic_field=sigue(campo), quadrupole_asymmetry=sigue(lee["eta"]),
                                          broadening=sigue(lambda: max(lee["ens"](), 0.01)), **comunes))
        return resultado

    def construir(self, libres=frozenset()):
        """Capas de Nexus (una por fase) con el estado actual, las variables de los parámetros de
        cada componente (ver parametros) y los id de las que van directamente en un sitio (las
        demás son externas para el ajuste)."""
        import nexus as nx

        variables, lectores, moviles = self.parametros(libres)
        adjuntas = set()
        capas = []
        for j, fase in enumerate(self.base["fases"]):
            indices = [i for i, k in sorted(self.base["fase_de"].items()) if k == j]
            mat = fase["material"]
            mat.hyperfine_sites = [h for i in indices for h in
                                   self.sitios(i, self.base["peso"][i], variables, lectores, moviles, adjuntas)]
            mat.lamb_moessbauer = float(np.clip(self.estado[indices[0]]["f"], 1e-4, 1.0))
            capas.append(nx.Layer(material=mat, thickness=max(self.estado[indices[0]]["espesor"], 0.01)))
        return capas, variables, adjuntas

    def sola(self, i, espesor):
        """Capa con solo la componente i (peso 1) y el espesor dado."""
        import nexus as nx

        variables, lectores, moviles = self.parametros()
        mat = nx.Material.Template(self.base["fases"][self.base["fase_de"][i]]["material"])
        mat.hyperfine_sites = self.sitios(i, 1.0, variables, lectores, moviles, set())
        mat.lamb_moessbauer = float(np.clip(self.estado[i]["f"], 1e-4, 1.0))
        return nx.Layer(material=mat, thickness=max(espesor, 0.01))

    def transmision_fuera(self, i):
        """Transmisión, lejos de las líneas, de la capa de la componente añadida i (sola en su fase)."""
        return float(refinar.calcular([self.sola(i, self.estado[i]["espesor"])], np.array([-1000.0, 1000.0])).max())

    def experimento(self, capas):
        import nexus as nx
        return nx.Experiment(beam=nx.Beam(polarization=0), objects=[nx.Sample(layers=capas)],
                             isotope=refinar.isotopo_nexus())

    def curvas(self):
        """Transmisión del modelo (con la escala y el fondo del ajuste, normalizada como los datos)
        y la de cada componente sola (su sitio en una capa con su parte del espesor de la fase)."""
        b = self.base
        capas, _, _ = self.construir()
        t = refinar.calcular(capas, b["velocidad"])
        modelo = b["scaling"] * t + b["background"]
        solas = []
        for i in range(len(b["tipos"])):
            ti = refinar.calcular([self.sola(i, self.estado[i]["espesor"] * b["peso"][i])], b["velocidad"])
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
        # regla=j;clave;i;k;c  (componentes desde 0: clave de j = k · clave de i + c)
        for j, clave, i, k, c in self.reglas:
            f.write(f"regla={j};{clave};{i};{k:.6g};{c:.6g}\n")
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


def admite(tipo, clave):
    """Si una componente del tipo dado tiene el parámetro (para ligarlo, ajustarlo o acoplarlo)."""
    if clave == "qs":
        return not tipo.startswith("singlete")
    if clave == "campo":
        return tipo.startswith("sextete")
    if clave in ("sigma", "d1"):
        return tipo.endswith("_dist")
    if clave == "e1":
        return tipo == "sextete_dist"
    return True


def intervalo(clave, tipo, x):
    return (AJUSTABLES_SEXTETE if tipo == "sextete_dist" else AJUSTABLES).get(clave, AJUSTABLES[clave])(x)


_PUNTOS = None


def puntos_gaussiana():
    """Puntos (en unidades de σ) y pesos normalizados de la gaussiana de Nexus con
    PUNTOS_DISTRIBUCION puntos: los de una distribución de σ cualquiera son u·σ con los mismos pesos.
    Con la FWHM 2.3548·σ de las distribuciones de Nexus del editor y del refinamiento, para que
    los sitios discretos den exactamente el mismo espectro."""
    global _PUNTOS
    if _PUNTOS is None:
        import nexus as nx

        d = nx.lib.distribution.Gaussian(PUNTOS_DISTRIBUCION, 2.3548)   # σ = 1
        d.DistributionFunction()
        w = np.array(d.weight, dtype=float)
        _PUNTOS = (np.array(d.delta, dtype=float), w / w.sum())
    return _PUNTOS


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
            elif orden == "restringir":
                editor.restringir(resto[0], resto[1:])
            else:
                raise ValueError(f"orden desconocida «{orden}»")
        except (Exception, SystemExit) as e:
            traceback.print_exc()
            salida.write(f"error={mensaje(e)}\n")
        salida.write("fin\n")
        salida.flush()


def mensaje(e):
    return " ".join(str(e).split()) or type(e).__name__
