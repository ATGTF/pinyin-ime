# 生成 assets/enwords.txt:常用英文词按常用度排序,一行一词(英文词联想用)
WORDS = """the of and a to in is you that it he was for on are as with his they i
at be this have from or one had by word but not what all were we when your can said
there use an each which she do how their if will up other about out many then them these so
some her would make like him into time has look two more write go see number no way could people
my than first water been call who oil its now find long down day did get come made may part
over new sound take only little work know place year live me back give most very after thing our
just name good sentence man think say great where help through much before line right too mean old any
same tell boy follow came want show also around form three small set put end does another well large must
big even such because turn here why ask went men read need land different home us move try kind
hand picture again change off play spell air away animal house point page letter mother answer found study still learn
should world high every near add food between own below country plant last school father keep tree never start city earth
eye light thought head under story saw left few while along might close something seem next hard open example begin
life always those both paper together got group often run dog horse cat bird fish five six seven eight nine ten
hello thank thanks please yes no ok okay good morning afternoon evening night today tomorrow yesterday week month year time
people way day man thing woman life child world school state family student group country problem hand part place case week
company system program question work government number night point home water room mother area money story fact month different lot
right study book eye job word though business issue side kind four head far black long both little house yes after since long provide
service around friend important father sit away until power hour game often yet line political end among ever stand bad lose however member pay law
meet car element set almost include continue later community much name five once white least president learn real change team minute best several idea kid body information nothing ago right lead social understand whether back watch together follow around parent only stop anything create public already speak others read level allow add office spend door health person art sure such war history party within grow result open change morning walk reason research girl boy early before himself air teacher force offer enough both education across although remember foot second boy walk example ease money everyone known sign certain toward economy slow valuable famous someone yourself government evening seem normal seven keep study stock direct red really relationship spend officer give you cat museum myself our industry judge happy children plane winter village eg resident drop affect attempt spectrum touch height map radio failure retirement entire film truly confidence horse debate justice rare visa monitoring wind audience rare spatial main debt academic violence widely emotion eastern east commit original ear expectation you breast sensitive too worry suffer heavily absolutely tongue illegal steel accompany weak farm hostile react curry approximately merit literally appointment pray diet quantity yours conscious mine sauce ownership basically allergy championship prospect blanket promote stimulus mechanism convince humanity crazy stretch literature coin curious fly blade surrounding temple province ocean surprise army governor margin basically generate champion dynamics hole absence driving wheel announce if buy thinking shout legally scatter broadcast propose opposition aim disorder judge publish constituting strip hobby around tournament ridge copyright needle nail string neck piano jury tropical latin component primitive cold drama elephant chili mixture stadium allowance beloved slice woundable infrastructure prospect
good new first last long great little own other old right big high different small large next early young important few public bad same able
love live life time hand part child eye woman place work week case point government company system number group men play learn practice round course change help line cause self sense project serving parts taught nation cry talk soon listen element region individual west situation instead eye witness eventually cover however our himself toward five step hold baby remember foot period plus only various door saying test ask experiment close ahead risk conservation german opinion stadium listen responsible radical conversation brief thigh dare prompt breast requirement sick prison partnership guy payment plus seriously speech quote anybody attire forbid scorer obey consequently teenager directory wedding synthetic grammar havoc benchmark edition transmission terrace admire alcohol arrange athlete barrier string ribbon stem escape broaden glory assured deformity doctrine joyful dancer feedback column abstract climate reservation dynamic charity circle
phone computer internet world china chinese english america american japan japanese korea korean beijing shanghai
january february march april may june july august september october november december monday tuesday wednesday thursday friday saturday sunday
red orange yellow green blue purple pink brown black white gray gold silver happy sad angry tired hungry busy free hot cold warm cool sunny rainy cloudy snowy windy spring summer autumn winter
one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty seventy eighty ninety hundred thousand million
apple banana orange grape lemon peach pear melon berry cherry mango table chair door window bed book pen pencil paper bag key car bus train plane boat bike phone watch clock computer keyboard mouse screen camera music movie game ball sport run jump swim read write listen speak teach learn work play eat drink sleep walk drive fly buy sell open close help thank welcome sorry excuse hello goodbye please yes no maybe today tonight tomorrow yesterday morning afternoon evening night week month year
family father mother brother sister friend teacher student doctor nurse driver farmer worker cook waiter actor singer writer artist engineer lawyer police officer baby child boy girl man woman people
school hospital home office shop store market restaurant hotel bank park zoo library museum cinema theater station airport street road bridge river lake mountain sea beach forest garden city town village country world sun moon star sky cloud rain snow wind fire water earth
dog cat bird fish rabbit mouse horse pig cow sheep chicken duck bear tiger lion monkey elephant panda snake frog
i you he she it we they me him her us them my your his its our their mine yours ours this that these those here there where when why how what who which am is are was were be been being have has had do does did will would shall should can could may might must
very too also just only even still already yet not now then here there always never often sometimes usually really quite rather almost nearly well fast slow together alone again further once twice ago away back out up down over under before after between through during without within about against toward from into of off on in at by for with as
go come get make take see know think say tell ask work seem feel try leave call need become mean put keep let begin help talk turn start show hear play run move live believe bring happen write sit stand lose pay meet include continue set learn change lead understand watch follow stop create speak read spend grow open walk win teach offer remember consider appear buy wait serve die send build stay fall cut reach kill remain suggest raise pass sell require report decide pull return explain hope develop carry break receive agree support hit produce eat cover catch choose deal deal
""".split()

seen = set()
out = []
for w in WORDS:
    w = w.strip().lower()
    if w and w not in seen and w.isalpha():
        seen.add(w)
        out.append(w)
with open("app/src/main/assets/enwords.txt", "w", encoding="utf-8") as f:
    f.write("\n".join(out) + "\n")
print("words:", len(out))
