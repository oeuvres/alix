<?xml version="1.0" encoding="UTF-8"?>
<!--

TEI to HTML, main flow of text

Part of Teinte https://github.com/oeuvres/teinte
BSD-3-Clause https://opensource.org/licenses/BSD-3-Clause
© 2019 Frederic.Glorieux@fictif.org et OPTEOS
© 2013 Frederic.Glorieux@fictif.org et LABEX OBVIL
© 2012 Frederic.Glorieux@fictif.org
© 2010 Frederic.Glorieux@fictif.org et École nationale des chartes
© 2007 Frederic.Glorieux@fictif.org
© 2005 ajlsm.com (Cybertheses)

XSLT 1.0 is compatible browser, PHP, Python, Java…
-->
<xsl:transform  version="1.0"
  exclude-result-prefixes="eg tei exsl h"
  xmlns:exsl="http://exslt.org/common"
  xmlns:h="http://www.w3.org/1999/xhtml"
  xmlns="http://www.w3.org/1999/xhtml"
  xmlns:eg="http://www.tei-c.org/ns/Examples"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
  <!-- Import shared templates -->
  <xsl:import href="../tei_common.xsl"/>
  <xsl:include href="tei_atts_html.xsl"/>
  <!-- What kind of root element to output ? html, div, article -->
  <xsl:param name="root" select="$html"/>
  <!-- test if there are code examples to js prettyprint -->
  <xsl:key match="eg:egXML|tei:tag" name="prettify" use="1"/>
  <!-- mainly in verse -->
  <xsl:variable name="verse" select="count(/*/tei:text/tei:body//tei:l) &gt; count(/*/tei:text/tei:body//tei:p)"/>
  <xsl:variable name="biblverse" select="count(/*/tei:text/tei:body//tei:l[tei:lb]) &gt; count(/*/tei:text/tei:body//tei:l[not(tei:lb)])"/>

  <!-- ========================================================
       01. Document structure
       Structural containers, divisions and their opening information.
       ======================================================== -->

  <xsl:template match="tei:front">

    <xsl:param name="level" select="count(ancestor::tei:group)"/>
    <section>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates select="node()">
        <xsl:with-param name="level" select="$level"/>

      </xsl:apply-templates>
    </section>
  </xsl:template>

  <xsl:template match="tei:back">

    <xsl:param name="notes" select="not(ancestor::tei:group)"/>
    <xsl:param name="level" select="count(ancestor::tei:group)"/>
    <xsl:choose>
      <xsl:when test="normalize-space(.) = ''"/>
      <xsl:otherwise>
        <section>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates select="node()">
            <xsl:with-param name="level" select="$level "/>

          </xsl:apply-templates>
        </section>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="tei:body">

    <xsl:param name="level" select="count(ancestor::tei:group)"/>
    <section>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates>
        <xsl:with-param name="level" select="$level "/>

      </xsl:apply-templates>
    </section>
  </xsl:template>

  <xsl:template match="tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6 | tei:div7 | tei:epilogue | tei:preface | tei:group | tei:prologue">

    <xsl:param name="level" select="count(ancestor::*) - 2"/>
    <section>
      <!-- Heading slugs are preferred; otherwise the section needs an anchor. -->
      <xsl:call-template name="atts">
        <xsl:with-param name="id">
          <xsl:choose>
            <xsl:when test="@xml:id"><xsl:value-of select="@xml:id"/></xsl:when>
            <xsl:when test="parent::tei:text or @ana or not(tei:head[normalize-space(.) != ''][not(@type = 'kicker' and following-sibling::tei:head)])">
              <xsl:call-template name="id"/>
            </xsl:when>
          </xsl:choose>
        </xsl:with-param>
        <xsl:with-param name="rend">
          <xsl:value-of select="@rend"/>
          level<xsl:value-of select="$level + 1"/>
          <xsl:if test="@type = 'act' and $verse"> verse</xsl:if>
        </xsl:with-param>
      </xsl:call-template>
      <!-- role attributes -->
      <xsl:choose>
        <xsl:when test="@type = 'bibliography'">
          <xsl:attribute name="role">doc-bibliography</xsl:attribute>
        </xsl:when>
        <xsl:when test="@type = 'chapter' or @type = 'act' or @type='article'">
          <xsl:attribute name="role">doc-chapter</xsl:attribute>
        </xsl:when>
        <xsl:when test="@type = 'glossary'">
          <xsl:attribute name="role">doc-glossary</xsl:attribute>
        </xsl:when>
        <xsl:when test="@type = 'index'">
          <xsl:attribute name="role">doc-index</xsl:attribute>
        </xsl:when>
        <xsl:when test="@type = 'part' or .//tei:div[@type = 'chapter' or @type = 'act' or @type='article']">
          <xsl:attribute name="role">doc-part</xsl:attribute>
        </xsl:when>
      </xsl:choose>
      <xsl:apply-templates select="node()">
        <xsl:with-param name="level" select="$level + 1"/>

      </xsl:apply-templates>
    </section>
  </xsl:template>

  <!-- 
  Sections, group opening infos in a <header> element
  -->
  <xsl:template name="div-header">
    <xsl:param name="level" select="1"/>

    <xsl:param name="tei" select="node()"/>
    <xsl:variable name="first" select="
      ($tei
      [not(self::text())]
      [not(self::tei:argument)]
      [not(self::tei:byline)]
      [not(self::tei:cb)]
      [not(self::tei:dateline)]
      [not(self::tei:div)]
      [not(self::tei:docAuthor)]
      [not(self::tei:docDate)]
      [not(self::tei:epigraph)]
      [not(self::tei:head)]
      [not(self::tei:index)]
      [not(self::tei:opener)]
      [not(self::tei:pb)]
      [not(self::tei:salute)]
      [not(self::tei:signed)])[1]
      "/>
    <xsl:choose>
      <!-- opener play the role of header -->
      <xsl:when test="$tei[self::tei:opener]">
        <xsl:apply-templates select="$tei/tei:opener">
          <xsl:with-param name="level" select="$level"/>

        </xsl:apply-templates>
        <div class="body">
          <xsl:apply-templates select="$tei">
            <xsl:with-param name="level" select="$level"/>

          </xsl:apply-templates>
        </div>
      </xsl:when>
      <xsl:when test="not($first)">
        <div class="body">
          <xsl:apply-templates select="$tei">
            <xsl:with-param name="level" select="$level"/>

          </xsl:apply-templates>
        </div>
      </xsl:when>
      <xsl:otherwise>
        <header>
          <xsl:apply-templates select="$first/preceding-sibling::node()">
            <xsl:with-param name="level" select="$level"/>

          </xsl:apply-templates>
        </header>
        <div class="body">
          <xsl:apply-templates select="$first | $first/following-sibling::node()[count(. | $tei) = count($tei)]">
            <xsl:with-param name="level" select="$level"/>

          </xsl:apply-templates>
        </div>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Floating division -->
  <xsl:template match="tei:floatingText">

    <aside>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </aside>
  </xsl:template>

  <!-- Cartouche d'entête d'acte -->
  <xsl:template match="tei:group/tei:text/tei:front ">

    <header>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
      <!-- VJ : inscire la mention "D'après témoin" -->
      <xsl:apply-templates mode="according" select=".//tei:witness[@ana='edited']"/>
    </header>
  </xsl:template>

  <!-- Éléments coupés de la sortie, ou à implémenter -->
  <xsl:template match="tei:divGen "/>

  <!-- ========================================================
       02. Headings and title pages
       Hierarchical headings, bookmarks and title-page content.
       ======================================================== -->

  <!-- Page de titre -->
  <xsl:template match="tei:titlePage">

    <section>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </section>
  </xsl:template>

  <xsl:template match="tei:titlePage/tei:performance"/>

  <!-- <h[1-6]> titres avec niveaux hiérarchiques génériques selon le nombre d'ancêtres, il est possible de paramétrer le niveau, pour commencer à 1 en haut de document généré -->
  <xsl:template match="tei:head">

    <xsl:param name="level" select="count(ancestor::*[tei:head])"/>
    <!-- get a slug for an idea -->
    <xsl:variable name="id">
      <xsl:apply-templates select="." mode="id"/>
    </xsl:variable>
    <xsl:variable name="name">
      <xsl:choose>
        <xsl:when test="normalize-space(.) = ''"/>
        <xsl:when test="@type = 'kicker' and following-sibling::tei:head"/>
        <xsl:when test="parent::tei:front | parent::tei:text | parent::tei:back ">h1</xsl:when>
        <xsl:when test="$level &lt; 1">h1</xsl:when>
        <xsl:when test="$level &gt; 6">h6</xsl:when>
        <xsl:otherwise>h<xsl:value-of select="$level"/></xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:if test="$name != ''">
      <xsl:apply-templates select="tei:pb"/>
      <xsl:element name="{$name}" namespace="http://www.w3.org/1999/xhtml">
        <xsl:call-template name="atts">
          <xsl:with-param name="rend">
            <xsl:value-of select="@rend"/>
            <xsl:if test="$verse"> verse </xsl:if>
            <xsl:if test="../@type != ''">
              <xsl:value-of select="concat(../@type, '-head')"/>
            </xsl:if>
          </xsl:with-param>
          <xsl:with-param name="id">
            <xsl:value-of select="$id"/>
          </xsl:with-param>
        </xsl:call-template>
        <xsl:attribute name="tabindex">-1</xsl:attribute>
        <xsl:for-each select="preceding-sibling::tei:head[1][@type = 'kicker']">
          <xsl:apply-templates/>
          <br/>
        </xsl:for-each>
        <xsl:apply-templates select="node()[not(self::tei:pb)]"/>
        <a class="bookmark" aria-hidden="true" href="#{$id}" data-noindex="">🔗</a>
      </xsl:element>
    </xsl:if>
  </xsl:template>

  <!-- Autres titres -->
  <xsl:template match="tei:titlePart">

    <div>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </div>
  </xsl:template>

  <!-- ========================================================
       03. Paragraphs and quotations
       Prose blocks, quotations and shared inline/block rendering.
       ======================================================== -->

  <!-- Quotation (may contain paragraphs) -->
  <xsl:template match="tei:epigraph | tei:exemplum | tei:remarks">

    <blockquote>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </blockquote>
  </xsl:template>

  <!-- labelled paragraphe container -->
  <xsl:template match="tei:classes | tei:content">

    <fieldset>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </fieldset>
  </xsl:template>

  <!-- Contains blocks, but are not sections -->
  <xsl:template match="tei:argument | tei:def | tei:docTitle | tei:entry | tei:form | tei:postscript  | tei:entry/tei:xr | tei:opener">

    <xsl:variable name="element">
      <xsl:choose>
        <xsl:when test="self::tei:opener">header</xsl:when>
        <xsl:otherwise>div</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:if test=". != ''">
      <xsl:element name="{$element}">
        <xsl:call-template name="atts"/>
        <xsl:apply-templates/>
      </xsl:element>
    </xsl:if>
  </xsl:template>

  <!-- Paragraph blocs (paragraphs are not allowed in it) -->
  <xsl:template match="tei:p">

    <!-- Possible prefix like an inline <speaker> -->
    <xsl:param name="prefix"/>
    <xsl:variable name="el">
      <xsl:choose>
        <!-- If a margin note contains a block level element, browser will complain with p//p -->
        <xsl:when test=".//tei:note[@place='margin']">div</xsl:when>
        <xsl:otherwise>p</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:element name="{$el}">
      <xsl:call-template name="atts">
        <xsl:with-param name="rend">
          <xsl:value-of select="@rend"/>
          <xsl:variable name="noindent">
            <xsl:call-template name="noindent"/>
          </xsl:variable>
          <xsl:if test="$noindent != ''"> noindent </xsl:if>
          <xsl:if test="@n"> no</xsl:if>
          <xsl:if test="tei:hi[contains(@rend, 'initial')]">
            <xsl:text> </xsl:text>
            <xsl:value-of select="tei:hi[starts-with(@rend, 'initial')]/@rend"/>
          </xsl:if>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:if test="@n">
        <small class="no">
          <xsl:choose>
            <xsl:when test="contains('-–—¶', @n)">¶</xsl:when>
            <xsl:otherwise>
              <xsl:attribute name="class">no round</xsl:attribute>
              <xsl:value-of select="@n"/>
            </xsl:otherwise>
          </xsl:choose>
        </small>
      </xsl:if>
      <!-- After numbering, possible prefix -->
      <xsl:copy-of select="$prefix"/>
      <xsl:apply-templates/>
      <xsl:if test=".=''"> </xsl:if>
    </xsl:element>
  </xsl:template>

  <xsl:template match="tei:acheveImprime | tei:approbation | tei:byline | tei:caption | tei:dateline | tei:desc | tei:docEdition | tei:docImprint | tei:imprimatur | tei:performance | tei:premiere | tei:printer | tei:privilege | tei:signed | tei:salute | tei:set | tei:trailer
    ">

    <xsl:variable name="el">
      <xsl:choose>
        <xsl:when test="self::tei:trailer">p</xsl:when>
        <xsl:when test="self::tei:docImprint">div</xsl:when>
        <xsl:when test="parent::tei:titlePage">p</xsl:when>
        <xsl:otherwise>div</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:if test="normalize-space(.) != '' ">
      <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
        <xsl:call-template name="atts"/>
        <xsl:apply-templates/>
      </xsl:element>
    </xsl:if>
  </xsl:template>

  <xsl:template match="tei:address">

    <address>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </address>
  </xsl:template>

  <xsl:template match="tei:ab">

    <xsl:choose>
      <xsl:when test="@type='hr'">
        <hr align="center" class="hr" width="30%"/>
      </xsl:when>
      <xsl:when test="@type='dots'">
        <hr align="center" width="70%">
          <xsl:call-template name="atts"/>
        </hr>
      </xsl:when>
      <xsl:when test="@type='rule'">
        <hr>
          <xsl:call-template name="atts"/>
        </hr>
      </xsl:when>
      <xsl:when test="normalize-space(.) = ''">
        <br>
          <xsl:call-template name="atts"/>
        </br>
      </xsl:when>
      <xsl:otherwise>
        <div>
          <xsl:call-template name="atts">
            <xsl:with-param name="rend">
              <xsl:value-of select="@rend"/>
              <xsl:if test="substring(normalize-space(.), 1, 1) = '*'"> star</xsl:if>
            </xsl:with-param>
          </xsl:call-template>
          <xsl:apply-templates/>
        </div>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="tei:bibl | tei:gloss | tei:label | tei:q | tei:quote | tei:said | tei:stage">

    <xsl:variable name="mixed" select="../text()[normalize-space(.) != '']"/>
    <xsl:choose>
      <xsl:when test="normalize-space(.) = ''">
        <xsl:apply-templates/>
      </xsl:when>
      <!-- inside mixed content, or line formatted text (? or tei:lb or ../tei:lb), should be inline -->
      <xsl:when test="$mixed  or parent::tei:p or parent::tei:s  or parent::tei:label">
        <xsl:call-template name="span">

          <xsl:with-param name="el">
            <xsl:choose>
              <xsl:when test="self::tei:gloss">dfn</xsl:when>
              <xsl:when test="self::tei:label">b</xsl:when>
              <xsl:when test="self::tei:stage">em</xsl:when>
              <xsl:when test="self::tei:q">q</xsl:when>
              <xsl:when test="self::tei:quote">q</xsl:when>
              <xsl:when test="self::tei:said">q</xsl:when>
              <xsl:otherwise>span</xsl:otherwise>
            </xsl:choose>
          </xsl:with-param>
        </xsl:call-template>
      </xsl:when>
      <xsl:when test="@corresp and contains(@type, 'embed')">
        <figure>
          <xsl:call-template name="atts">
            <xsl:with-param name="rend">
              <xsl:value-of select="@rend"/>
              <xsl:text> corresp</xsl:text>
            </xsl:with-param>
          </xsl:call-template>
          <figcaption>
            <xsl:call-template name="atts"/>
            <xsl:attribute name="xml:base">
              <xsl:value-of select="@corresp"/>
            </xsl:attribute>
            <xsl:apply-templates/>
          </figcaption>
        </figure>
      </xsl:when>
      <xsl:otherwise>
        <xsl:variable name="el">
          <xsl:choose>
            <xsl:when test="self::tei:label and parent::tei:figure">figcaption</xsl:when>
            <xsl:when test="self::tei:label">p</xsl:when>
            <xsl:when test="self::tei:q">blockquote</xsl:when>
            <xsl:when test="self::tei:quote">blockquote</xsl:when>
            <xsl:otherwise>p</xsl:otherwise>
          </xsl:choose>
        </xsl:variable>
        <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="atts">
            <xsl:with-param name="rend">
              <xsl:value-of select="@rend"/>
              <xsl:if test="@corresp"> corresp</xsl:if>
            </xsl:with-param>
          </xsl:call-template>
          <xsl:apply-templates/>
        </xsl:element>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Titre d'une liste -->
  <xsl:template match="tei:quote/tei:head">

    <p class="head">
      <xsl:apply-templates/>
    </p>
  </xsl:template>

  <xsl:template match="tei:cit">

    <xsl:variable name="mixed" select="../text()[normalize-space(.) != '']"/>
    <xsl:choose>
      <xsl:when test="$mixed">
        <span>
          <xsl:call-template name="atts"/>
          <xsl:for-each select="*">
            <xsl:if test="position() != 1">
              <xsl:text> </xsl:text>
            </xsl:if>
            <xsl:apply-templates select="."/>
          </xsl:for-each>
        </span>
      </xsl:when>
      <xsl:otherwise>
        <xsl:call-template name="div"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- ========================================================
       04. Lists and dictionaries
       Lists, glossary entries and their labels.
       ======================================================== -->

  <!-- Différentes listes, avec prise en charge xhtml correcte des titres (inclus dans un blockquote)  -->
  <xsl:template match="tei:list | tei:listWit | tei:recordHist">

    <xsl:variable name="el">
      <xsl:choose>
        <xsl:when test="contains(' ordered ol Décimale ', concat(' ', @type, ' ')) ">ol</xsl:when>
        <xsl:when test="contains(' A A. A) a a) a. decimal Décimal decimal-leading-zero 1 1. 1° 1) I I. lower-alpha lower-latin ol upper-alpha upper-latin upper-roman  ', concat(' ', @rend, ' ')) ">ol</xsl:when>
        <xsl:otherwise>ul</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <!-- test if items as already items -->
    <xsl:variable name="first" select="substring(normalize-space(tei:item), 1, 1)"/>
    <xsl:variable name="none" select="$first != '' and contains('-–—•1', $first)"/>
    <xsl:choose>
      <!-- liste titrée à mettre dans un conteneur-->
      <xsl:when test="tei:head">
        <div class="{local-name()}">
          <xsl:apply-templates select="tei:head"/>
          <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
            <xsl:call-template name="atts">
              <xsl:with-param name="rend">
                <xsl:value-of select="@rend"/>
                <xsl:if test="$none"> none</xsl:if>
              </xsl:with-param>
            </xsl:call-template>
            <xsl:apply-templates select="*[local-name() != 'head']"/>
          </xsl:element>
        </div>
      </xsl:when>
      <xsl:otherwise>
        <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="atts">
            <xsl:with-param name="rend">
              <xsl:value-of select="@rend"/>
              <xsl:if test="$none"> none</xsl:if>
              <xsl:text> </xsl:text>
              <!-- bad TEI practice, from odt/tei with  -->
              <xsl:value-of select="tei:item[1]/@rend"/>
            </xsl:with-param>
          </xsl:call-template>
          <xsl:apply-templates/>
        </xsl:element>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="tei:listBibl | tei:listPerson">

    <div>
      <xsl:call-template name="atts">
        <xsl:with-param name="noindex" select="true()"/>
      </xsl:call-template>
      <xsl:apply-templates/>
    </div>
  </xsl:template>

  <!-- Liste de type index -->
  <xsl:template match="tei:list[@type='index']">

    <div>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates select="tei:head"/>
      <!-- s'il n'y a pas de division spéciale, barre de lettres -->
      <ul class="index">
        <xsl:apply-templates select="*[local-name() != 'head']"/>
      </ul>
    </div>
  </xsl:template>

  <!-- Titre d'une liste -->
  <xsl:template match="tei:list/tei:head | tei:listBibl/tei:head">

    <p class="{name(..)}">
      <xsl:apply-templates/>
    </p>
  </xsl:template>

  <!-- <item>, item de liste -->
  <xsl:template match="tei:item">

    <li>
      <xsl:call-template name="atts"/>
      <!-- unplug, maybe expensive -->
      <xsl:choose>
        <xsl:when test="not(*) and contains(@rend, 'card')">
          <span class="item">
            <xsl:apply-templates/>
          </span>
        </xsl:when>
        <xsl:otherwise>
          <xsl:apply-templates/>
        </xsl:otherwise>
      </xsl:choose>
    </li>
  </xsl:template>

  <!-- label in list, let CSS work for numbering -->
  <xsl:template match="tei:list/tei:label">

    <li>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </li>
  </xsl:template>

  <!-- term list -->
  <xsl:template match="tei:list[@type='gloss']">

    <xsl:choose>
      <!-- liste titrée à mettre dans un conteneur-->
      <xsl:when test="tei:head">
        <div class="{local-name()}">
          <xsl:apply-templates select="tei:head"/>
          <dl>
            <xsl:call-template name="atts">
              <xsl:with-param name="class">dl</xsl:with-param>
            </xsl:call-template>
            <xsl:apply-templates select="*[local-name() != 'head']"/>
          </dl>
        </div>
      </xsl:when>
      <xsl:otherwise>
        <dl>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </dl>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="tei:list[@type='gloss']/tei:label">

    <dt>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </dt>
  </xsl:template>

  <xsl:template match="tei:list[@type='gloss']/tei:item">

    <dd>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </dd>
  </xsl:template>

  <!-- Glossary like dictionary entry -->
  <xsl:template match="tei:entryFree">

    <div>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </div>
  </xsl:template>

  <xsl:template match="tei:xr">

    <div>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </div>
  </xsl:template>

  <!-- ========================================================
       05. Tables
       Tables, captions, columns, rows and cells.
       ======================================================== -->

  <!-- table  -->
  <xsl:template match="tei:table">

    <div class="table-container">
      <table>
        <xsl:call-template name="atts">
          <xsl:with-param name="rend">
            <xsl:choose>
              <xsl:when test="@rend">
                <xsl:value-of select="@rend"/>
              </xsl:when>
              <xsl:otherwise>table</xsl:otherwise>
            </xsl:choose>
          </xsl:with-param>
        </xsl:call-template>
        <xsl:apply-templates/>
      </table>
    </div>
  </xsl:template>

  <xsl:template match="tei:table/tei:head">

    <caption>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </caption>
  </xsl:template>

  <xsl:template match="tei:table/tei:spanGrp">

    <colgroup>
      <xsl:apply-templates/>
    </colgroup>
  </xsl:template>

  <xsl:template match="tei:table/tei:spanGrp/tei:span">

    <col>
      <xsl:call-template name="atts"/>
    </col>
  </xsl:template>

  <!-- ligne -->
  <xsl:template match="tei:row">

    <tr>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </tr>
  </xsl:template>

  <!-- Cellule  -->
  <xsl:template match="tei:cell">

    <xsl:variable name="el">
      <xsl:choose>
        <xsl:when test="@role='label'">th</xsl:when>
        <xsl:when test="../@role='label'">th</xsl:when>
        <xsl:otherwise>td</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
      <xsl:call-template name="atts"/>
      <xsl:if test="@rows &gt; 1">
        <xsl:attribute name="rowspan">
          <xsl:value-of select="@rows"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:if test="@cols &gt; 1">
        <xsl:attribute name="colspan">
          <xsl:value-of select="@cols"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:apply-templates/>
    </xsl:element>
  </xsl:template>

  <!-- ========================================================
       06. Poetry and theatre
       Verse, speech, speakers, cast lists and poetic spacing.
       ======================================================== -->

  <!-- To think, rendering ? -->
  <xsl:template match="tei:sp">

    <div>
      <xsl:call-template name="atts">
        <xsl:with-param name="id">
          <xsl:call-template name="id"/>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:apply-templates/>
    </div>
  </xsl:template>

  <!-- <speaker> inline with first 
    Iul. O Romeo, Romeo, wherefore art thou Romeo?
    Nicolas. — Des ennemis se sont réfugiés…
  -->
  <xsl:template match="tei:sp[@rend='float'][tei:l|tei:p]">

    <div>
      <xsl:call-template name="atts">
        <xsl:with-param name="id">
          <xsl:call-template name="id"/>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:variable name="prefix">
        <span class="speaker" data-noindex="">
          <xsl:apply-templates select="tei:speaker/node()"/>
          <span class="sep"> — </span>
        </span>
      </xsl:variable>
      <xsl:for-each select="*[not(self::tei:speaker)]">
        <xsl:choose>
          <xsl:when test="position() = 1">
            <xsl:apply-templates select=".">
              <xsl:with-param name="prefix" select="$prefix"/>
            </xsl:apply-templates>
          </xsl:when>
          <xsl:otherwise>
            <xsl:apply-templates select="."/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </div>
  </xsl:template>

  <xsl:template match="tei:castList">

    <div>
      <xsl:call-template name="atts">
        <xsl:with-param name="id">
          <xsl:call-template name="id"/>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:apply-templates select="tei:head | tei:p"/>
      <ul class="castList">
        <xsl:for-each select="*[not(self::tei:head) and not(self::tei:p)]">
          <li>
            <xsl:call-template name="atts"/>
            <xsl:apply-templates select="."/>
          </li>
        </xsl:for-each>
      </ul>
    </div>
  </xsl:template>

  <xsl:template match="tei:castItem">

    <xsl:apply-templates/>
  </xsl:template>

  <xsl:template match="tei:castGroup">

    <xsl:apply-templates select="tei:head | tei:note | tei:roleDesc"/>
    <ul class="castGroup">
      <xsl:for-each select="*">
        <li>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates select="."/>
        </li>
      </xsl:for-each>
    </ul>
  </xsl:template>

  <!-- vers, strophe -->
  <xsl:template match="tei:lg">

    <div>
      <xsl:call-template name="atts">
        <xsl:with-param name="rend">
          <xsl:value-of select="@rend"/>
          <xsl:if test="@part">
            <xsl:text> part-</xsl:text>
            <xsl:value-of select="translate(@part, 'fimy', 'FIMY')"/>
          </xsl:if>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:apply-templates/>
    </div>
  </xsl:template>

  <xsl:template name="l-n">
    <xsl:choose>
      <xsl:when test="@n">
        <xsl:value-of select="@n"/>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <!-- ligne (ex : vers) -->
  <xsl:template match="tei:l">

    <xsl:param name="prefix"/>
    <xsl:variable name="n">
      <xsl:call-template name="l-n"/>
    </xsl:variable>
    <xsl:choose>
      <!-- probablement vers vide pour espacement -->
      <xsl:when test="normalize-space(.) =''">
        <br/>
      </xsl:when>
      <xsl:otherwise>
        <div>
          <xsl:variable name="pos">
            <xsl:number/>
          </xsl:variable>
          <xsl:call-template name="atts">
            <xsl:with-param name="rend">
              <xsl:value-of select="@rend"/>
              <xsl:if test="@part">
                <xsl:text> part-</xsl:text>
                <xsl:value-of select="translate(@part, 'fimy', 'FIMY')"/>
              </xsl:if>
              <xsl:if test="@met">
                <xsl:text> </xsl:text>
                <xsl:value-of select="@met"/>
              </xsl:if>
              <xsl:if test="$biblverse"> biblverse</xsl:if>
              <!-- first verse in stanza -->
              <xsl:choose>
                <!-- Not in a stanza -->
                <xsl:when test="not(parent::tei:lg)"/>
                <!-- Is it a broken verse to align ? -->
                <xsl:when test="@part and @part != 'I'">
                  <!-- search if previous verse should be aligned -->
                  <xsl:for-each select="preceding::tei:l[@part='I'][1]">
                    <xsl:variable name="first">
                      <xsl:number/>
                    </xsl:variable>
                    <xsl:choose>
                      <xsl:when test="$first != 1"/>
                      <xsl:when test="not(parent::tei:lg)"/>
                      <xsl:when test="not(parent::tei:lg/@part) or parent::tei:lg/@part = 'I'"> first</xsl:when>
                    </xsl:choose>
                  </xsl:for-each>
                </xsl:when>
                <xsl:when test="$pos != 1"/>
                <!-- first but in a stanza fragment-->
                <xsl:when test="parent::tei:lg/@part and parent::tei:lg/@part != 'I'"/>
                <!-- first verse in a stanza -->
                <xsl:when test="$pos = 1">
                  <xsl:text> first</xsl:text>
                </xsl:when>
              </xsl:choose>
            </xsl:with-param>
          </xsl:call-template>
          <xsl:choose>
            <xsl:when test="not(number($n))"/>
            <xsl:when test="$n &lt; 1"/>
            <!-- previous verse has same number, usually a rupted verse -->
            <xsl:when test="@part='M' or @part='F'"/>
            <!-- line number could be multiple in a file, do not check repeated number in broken verses  -->
            <xsl:when test="ancestor::tei:quote"/>
            <!-- Biblcal verse -->
            <xsl:when test="$biblverse">
              <small class="no">
                <xsl:value-of select="$n"/>
                <xsl:text>. </xsl:text>
              </small>
            </xsl:when>
            <xsl:when test="($n mod 5) = 0">
              <small class="l-n">
                <xsl:value-of select="$n"/>
                <xsl:text> </xsl:text>
              </small>
            </xsl:when>
          </xsl:choose>
          <!-- After numbering, possible prefix like a <speaker> -->
          <xsl:copy-of select="$prefix"/>
          <!-- Rupted verse, get the exact spacer from previous verse -->
          <xsl:variable name="txt">
            <xsl:call-template name="lspacer"/>
          </xsl:variable>
          <xsl:if test="normalize-space($txt) != ''">
            <span class="spacer" style="visibility: hidden;">
              <xsl:value-of select="$txt"/>
            </span>
          </xsl:if>
          <xsl:apply-templates/>
        </div>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Poetic information, rendering? -->
  <xsl:template match="tei:caesura">
    <xsl:text> </xsl:text>
  </xsl:template>

  <!-- ========================================================
       07. Typography
       Character-level rendering and editorial emphasis.
       ======================================================== -->

  <!-- <hi>, mise en forme typo générique -->
  <xsl:template match="tei:hi">
    <xsl:variable name="rend" select="translate(@rend, $idfrom, $idto)"/>
    <xsl:variable name="html-rend" select="contains(' b big em i s small strike strong sub sup tt u var ', concat(' ', $rend, ' '))"/>
    <xsl:if test=". != ''">
      <xsl:variable name="el">
        <xsl:choose>
          <xsl:when test="$html-rend"><xsl:value-of select="$rend"/></xsl:when>
          <xsl:when test="$rend = '' or starts-with($rend, 'it')">i</xsl:when>
          <xsl:when test="contains($rend, 'bold') or contains($rend, 'gras')">b</xsl:when>
          <xsl:when test="starts-with($rend, 'ind')">sub</xsl:when>
          <xsl:when test="starts-with($rend, 'exp')">sup</xsl:when>
          <xsl:when test="starts-with($rend, 'var')">var</xsl:when>
          <xsl:otherwise>span</xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <xsl:variable name="class-rend">
        <xsl:choose>
          <xsl:when test="$html-rend"/>
          <xsl:when test="$el = 'var'"><xsl:value-of select="substring-after($rend, 'var')"/></xsl:when>
          <xsl:otherwise><xsl:value-of select="@rend"/></xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <xsl:variable name="style">
        <xsl:choose>
          <!-- DOCX highlight colors. -->
          <xsl:when test="$el = 'span' and contains($rend, 'bg_')">
            <xsl:variable name="color" select="substring-before(concat(substring-after($rend, 'bg_'), ' '), ' ')"/>
            <xsl:text>background-color:</xsl:text>
            <xsl:if test="string-length($color) = 6 and translate(substring($color, 1, 1), '0123456789abcdefABCDEF', '') = ''">#</xsl:if>
            <xsl:value-of select="$color"/>
            <xsl:text>;</xsl:text>
          </xsl:when>
          <xsl:when test="$el = 'span' and starts-with($rend, 'sc')">font-variant:small-caps;</xsl:when>
          <xsl:otherwise><xsl:value-of select="@style"/></xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
        <xsl:call-template name="atts">
          <xsl:with-param name="rend" select="$class-rend"/>
          <xsl:with-param name="style" select="$style"/>
        </xsl:call-template>
        <xsl:apply-templates/>
      </xsl:element>
    </xsl:if>
  </xsl:template>

  <!-- Create an html5 inline element, differents tests done to ensure quality of output -->
  <xsl:template match="tei:actor | tei:c | tei:caes | tei:castGroup/tei:head | tei:code | tei:distinct | tei:emph | tei:fw | tei:ident | tei:institution | tei:heraldry | tei:locus | tei:mentioned | tei:metamark | tei:nameLink | tei:phr | tei:biblFull/tei:publicationStmt/tei:pubPlace | tei:role | tei:roleDesc | tei:seg[@rend] | tei:seg[@type] | tei:sic | tei:soCalled | tei:u | tei:seg[@ana]" name="span">

    <xsl:param name="el">
      <xsl:choose>
        <xsl:when test="self::tei:code">code</xsl:when>
        <xsl:when test="self::tei:distinct">em</xsl:when>
        <xsl:when test="self::tei:emph">em</xsl:when>
        <xsl:when test="self::tei:fw">small</xsl:when>
        <xsl:when test="self::tei:ident">b</xsl:when>
        <xsl:when test="self::tei:mentioned">em</xsl:when>
        <xsl:when test="self::tei:sic">em</xsl:when>
        <xsl:when test="self::tei:soCalled">em</xsl:when>
        <xsl:when test="self::tei:u">u</xsl:when>
        <xsl:otherwise>span</xsl:otherwise>
      </xsl:choose>
    </xsl:param>
    <xsl:choose>
      <xsl:when test=".=''"/>
      <!-- bad tag, with spaces only, tested, not too expensive -->
      <xsl:when test="translate(.,'  ,:;.','')=''">
        <xsl:apply-templates/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </xsl:element>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Go throw with no html effect -->
  <xsl:template match="tei:seg | tei:imprint |  tei:pubPlace | tei:glyph ">

    <xsl:apply-templates/>
  </xsl:template>

  <!-- ========================================================
       08. Semantic inline elements
       Numbers, dates, words, names and analytical annotations.
       ======================================================== -->

  <!-- Normalized inline values: TEI to HTML

       <date>XVIIe</date>
         <data class="date" value="XVIIe">XVII<sup>e</sup></data>
       <date type="century">XVIIe</date>
         <data class="date century" value="XVIIe">XVII<sup>e</sup></data>
       <date type="dynasty">XVIIe</date>
         <data class="date dynasty" value="XVIIe">XVII<sup>e</sup></data>
       <date when="1874-05-12">12 mai 1874</date>
         <data class="date" value="1874-05-12">12 mai 1874</data>
       <date from="1914" to="1918">1914–1918</date>
         <data class="date" value="1914/1918">1914–1918</data>
       <num>XVIIe</num>
         <data class="num" value="17e">XVII<sup>e</sup></data>
       <num type="ordinal">3e</num>
         <data class="num ordinal" value="3e">3<sup>e</sup></data>
       <num value="42">quarante-deux</num>
         <data class="num" value="42">quarante-deux</data>
       <persName key="Jean-Jacques Rousseau">J.-J. Rousseau</persName>
         <data class="persName" value="Jean-Jacques Rousseau">J.-J. Rousseau</data>
       <orgName key="BIE">Bureau international d’éducation</orgName>
         <data class="orgName" value="BIE">Bureau international d’éducation</data>
       <w lemma="aller">vais</w>
         <data class="w" value="aller">vais</data>
       <measure quantity="12" unit="kg">douze kilogrammes</measure>
         <data class="measure" value="12 kg">douze kilogrammes</data>
       <choice><abbr>BIE</abbr><expan>Bureau international d’éducation</expan></choice>
         <data class="choice" value="BIE">Bureau international d’éducation</data>

       Contract: one data element with a nonempty value = one lexical token.
       First class identifies the source TEI element; subsequent classes qualify it.
       Keep the displayed spelling and markup, including markup events in analysis.
       A Roman ordinal date does not imply a century. The outer annotation wins
       over nested values. Do not combine notes or excluded subtrees into a token.
       Titles are independent of lexical annotation. -->
  <xsl:template name="semantic-data">
    <xsl:param name="value"/>
    <xsl:param name="class"/>
    <xsl:param name="attributes" select="true()"/>
    <xsl:param name="content"><xsl:apply-templates/></xsl:param>
    <xsl:variable name="nodes" select="exsl:node-set($content)/node()"/>
    <xsl:variable name="excluded" select="descendant::tei:note or $nodes/descendant-or-self::*[@data-noindex]"/>
    <xsl:choose>
      <xsl:when test="normalize-space($value) != '' and normalize-space($content) != '' and not($excluded)">
        <data value="{$value}">
          <xsl:choose>
            <xsl:when test="$attributes">
              <xsl:call-template name="atts">
                <xsl:with-param name="class" select="$class"/>
                <xsl:with-param name="minimal" select="true()"/>
              </xsl:call-template>
            </xsl:when>
            <xsl:otherwise>
              <!-- The containing anchor already carries global attributes. -->
              <xsl:call-template name="class">
                <xsl:with-param name="class" select="$class"/>
                <xsl:with-param name="minimal" select="true()"/>
              </xsl:call-template>
            </xsl:otherwise>
          </xsl:choose>
          <xsl:choose>
            <xsl:when test="$nodes/descendant-or-self::h:data"><xsl:apply-templates select="$nodes" mode="atomic-content"/></xsl:when>
            <xsl:otherwise><xsl:copy-of select="$content"/></xsl:otherwise>
          </xsl:choose>
        </data>
      </xsl:when>
      <xsl:when test="$attributes and ($class != '' or @xml:id or @xml:lang or @xml:base or @rend or @rendition or @style or @ana or @subtype or @role or @evidence or @place)">
        <span>
          <xsl:call-template name="atts">
            <xsl:with-param name="class" select="$class"/>
            <xsl:with-param name="minimal" select="true()"/>
          </xsl:call-template>
          <xsl:copy-of select="$content"/>
        </span>
      </xsl:when>
      <xsl:otherwise><xsl:copy-of select="$content"/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Preserve rendered markup inside a lexical unit. -->
  <xsl:template match="@* | node()" mode="atomic-content">
    <xsl:copy><xsl:apply-templates select="@* | node()" mode="atomic-content"/></xsl:copy>
  </xsl:template>

  <!-- The outer normalized value wins; retain any useful inner HTML attributes. -->
  <xsl:template match="h:data" mode="atomic-content">
    <xsl:choose>
      <xsl:when test="@*[name() != 'value']">
        <span><xsl:copy-of select="@*[name() != 'value']"/><xsl:apply-templates mode="atomic-content"/></span>
      </xsl:when>
      <xsl:otherwise><xsl:apply-templates mode="atomic-content"/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Evaluate a Roman numeral; the caller checks its canonical spelling. -->
  <xsl:template name="roman-value">
    <xsl:param name="roman"/>
    <xsl:param name="total" select="0"/>
    <xsl:param name="previous" select="0"/>
    <xsl:choose>
      <xsl:when test="$roman = ''"><xsl:value-of select="$total"/></xsl:when>
      <xsl:otherwise>
        <xsl:variable name="digit" select="substring($roman, string-length($roman))"/>
        <xsl:variable name="value">
          <xsl:choose>
            <xsl:when test="$digit = 'I'">1</xsl:when>
            <xsl:when test="$digit = 'V'">5</xsl:when>
            <xsl:when test="$digit = 'X'">10</xsl:when>
            <xsl:when test="$digit = 'L'">50</xsl:when>
            <xsl:when test="$digit = 'C'">100</xsl:when>
            <xsl:when test="$digit = 'D'">500</xsl:when>
            <xsl:when test="$digit = 'M'">1000</xsl:when>
          </xsl:choose>
        </xsl:variable>
        <xsl:call-template name="roman-value">
          <xsl:with-param name="roman" select="substring($roman, 1, string-length($roman) - 1)"/>
          <xsl:with-param name="total" select="$total + $value * (1 - 2 * (number($value) &lt; $previous))"/>
          <xsl:with-param name="previous" select="number($value)"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Extract the leading Arabic or Roman numeral, stopping at the first other character. -->
  <xsl:template name="ordinal-base">
    <xsl:param name="text" select="string(.)"/>
    <xsl:param name="alphabet">
      <xsl:choose>
        <xsl:when test="contains('0123456789', substring($text, 1, 1))">0123456789</xsl:when>
        <xsl:otherwise>IVXLCDMivxlcdm</xsl:otherwise>
      </xsl:choose>
    </xsl:param>
    <xsl:if test="$text != '' and contains($alphabet, substring($text, 1, 1))">
      <xsl:value-of select="substring($text, 1, 1)"/>
      <xsl:call-template name="ordinal-base">
        <xsl:with-param name="text" select="substring($text, 2)"/>
        <xsl:with-param name="alphabet" select="$alphabet"/>
      </xsl:call-template>
    </xsl:if>
  </xsl:template>

  <!-- Render an unmarked compact alphabetic suffix as superscript. Preserve explicit markup. -->
  <xsl:template name="ordinal-content">
    <xsl:param name="base"/>
    <xsl:variable name="suffix" select="substring(., string-length($base) + 1)"/>
    <xsl:choose>
      <xsl:when test="not(*) and $base != '' and $suffix != ''
        and translate($suffix, '0123456789 &#x9;&#xA;&#xD;&#xA0;&#x202F;.,:;!?/–—-()[]°ºªᵉʳᵈᵗʰˢⁿ', '') = $suffix">
        <xsl:value-of select="$base"/><sup><xsl:value-of select="$suffix"/></sup>
      </xsl:when>
      <xsl:otherwise><xsl:apply-templates/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Ordinary ordinals have an Arabic canonical value. An untyped num with
       a recognizable compact ordinal suffix is also an ordinal; do not guess
       arbitrary suffixes (e.g. units). Other numbers use explicit @value. -->
  <xsl:template match="tei:num">
    <xsl:variable name="base"><xsl:call-template name="ordinal-base"/></xsl:variable>
    <xsl:variable name="roman" select="translate($base, 'ivxlcdm', 'IVXLCDM')"/>
    <xsl:variable name="suffix" select="substring(., string-length($base) + 1)"/>
    <xsl:variable name="ordinal" select="@type = 'ordinal' or (not(@type) and $base != '' and $suffix != ''
      and contains(' e E er re st nd rd th ᵉ ᵉʳ ʳᵉ ˢᵗ ⁿᵈ ʳᵈ ᵗʰ .º .ª º ª ', concat(' ', $suffix, ' ')))"/>
    <xsl:variable name="compact" select="$ordinal and $base != '' and (
      $suffix = '' or $suffix = '.' or $suffix = '.º' or $suffix = '.ª'
      or translate($suffix, '0123456789 &#x9;&#xA;&#xD;&#xA0;&#x202F;.,:;!?/–—-()[]', '') = $suffix)"/>
    <xsl:variable name="number">
      <xsl:choose>
        <xsl:when test="number(@value) = number(@value)"><xsl:value-of select="number(@value)"/></xsl:when>
        <xsl:when test="$compact and number($base) = number($base)"><xsl:value-of select="number($base)"/></xsl:when>
        <xsl:when test="$compact and $roman != '' and translate($roman, 'IVXLCDM', '') = ''">
          <xsl:variable name="n"><xsl:call-template name="roman-value"><xsl:with-param name="roman" select="$roman"/></xsl:call-template></xsl:variable>
          <xsl:if test="number($n) &gt; 0 and number($n) &lt; 4000">
            <xsl:variable name="canonical"><xsl:number value="$n" format="I"/></xsl:variable>
            <xsl:if test="$canonical = $roman"><xsl:value-of select="$n"/></xsl:if>
          </xsl:if>
        </xsl:when>
      </xsl:choose>
    </xsl:variable>
    <xsl:variable name="value">
      <xsl:choose>
        <xsl:when test="$ordinal and number($number) &gt; 0 and number($number) = floor(number($number))"><xsl:value-of select="concat($number, 'e')"/></xsl:when>
        <xsl:when test="@value"><xsl:value-of select="normalize-space(@value)"/></xsl:when>
      </xsl:choose>
    </xsl:variable>
    <xsl:call-template name="semantic-data">
      <xsl:with-param name="value" select="$value"/>
      <xsl:with-param name="content">
        <xsl:choose>
          <xsl:when test="$ordinal"><xsl:call-template name="ordinal-content"><xsl:with-param name="base" select="$base"/></xsl:call-template></xsl:when>
          <xsl:otherwise><xsl:apply-templates/></xsl:otherwise>
        </xsl:choose>
      </xsl:with-param>
    </xsl:call-template>
  </xsl:template>

  <!-- Normalize Roman ordinal dates without identifying them as centuries.
       Keep explicit dates and intervals. Only a declared century or a matching
       Roman ordinal and conventional century bounds uses the Roman value.
       Uncertain bounds are not equivalent to the duration of a period. -->
  <xsl:template name="date-value">
    <xsl:variable name="text" select="normalize-space(.)"/>
    <xsl:variable name="roman" select="translate(substring($text, 1, string-length($text) - 1), 'ivxlcdm', 'IVXLCDM')"/>
    <xsl:variable name="suffix" select="substring($text, string-length($text))"/>
    <xsl:variable name="roman-number">
      <xsl:if test="$roman != '' and translate($roman, 'IVXLCDM', '') = '' and contains('eEᵉ', $suffix)">
        <xsl:variable name="n"><xsl:call-template name="roman-value"><xsl:with-param name="roman" select="$roman"/></xsl:call-template></xsl:variable>
        <xsl:if test="number($n) &gt; 0 and number($n) &lt; 4000">
          <xsl:variable name="canonical"><xsl:number value="$n" format="I"/></xsl:variable>
          <xsl:if test="$canonical = $roman"><xsl:value-of select="$n"/></xsl:if>
        </xsl:if>
      </xsl:if>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="@when != ''"><xsl:value-of select="normalize-space(@when)"/></xsl:when>
      <xsl:when test="@from and @to and number(@from) &gt; 0 and number(@to) mod 100 = 0
        and number(@to) - number(@from) = 99 and number(@to) div 100 &lt; 4000
        and (@type = 'century' or number($roman-number) = number(@to) div 100)">
        <xsl:number value="number(@to) div 100" format="I"/><xsl:text>e</xsl:text>
      </xsl:when>
      <xsl:when test="@from or @to"><xsl:value-of select="concat(normalize-space(@from), '/', normalize-space(@to))"/></xsl:when>
      <xsl:when test="@notBefore or @notAfter"/>
      <xsl:when test="$roman-number != ''"><xsl:value-of select="concat($roman, 'e')"/></xsl:when>
      <xsl:when test="string-length($text) = 4 and translate($text, '0123456789', '') = ''"><xsl:value-of select="$text"/></xsl:when>
      <xsl:when test="(string-length($text) = 7 or string-length($text) = 10)
        and substring($text, 5, 1) = '-'
        and (string-length($text) = 7 or substring($text, 8, 1) = '-')
        and translate(concat(substring($text, 1, 4), substring($text, 6, 2), substring($text, 9)), '0123456789', '') = ''
        and number(substring($text, 6, 2)) &gt;= 1 and number(substring($text, 6, 2)) &lt;= 12
        and (string-length($text) = 7 or (number(substring($text, 9, 2)) &gt;= 1 and number(substring($text, 9, 2)) &lt;= 31))">
        <xsl:value-of select="$text"/>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <!-- Dates use data, including dates for which HTML time cannot express the value. -->
  <xsl:template match="tei:date | tei:docDate | tei:origDate">
    <xsl:variable name="value"><xsl:call-template name="date-value"/></xsl:variable>
    <xsl:variable name="roman-ordinal" select="string-length($value) &gt; 1 and substring($value, string-length($value)) = 'e'
      and translate(substring($value, 1, string-length($value) - 1), 'IVXLCDM', '') = ''"/>
    <xsl:variable name="base"><xsl:if test="$roman-ordinal and translate(., 'ivxlcdmEᵉ', 'IVXLCDMee') = $value"><xsl:value-of select="substring(., 1, string-length(.) - 1)"/></xsl:if></xsl:variable>
    <xsl:variable name="data">
      <xsl:call-template name="semantic-data">
        <xsl:with-param name="value" select="$value"/>
        <xsl:with-param name="content"><xsl:call-template name="ordinal-content"><xsl:with-param name="base" select="$base"/></xsl:call-template></xsl:with-param>
      </xsl:call-template>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="parent::tei:div"><div class="date"><xsl:copy-of select="$data"/></div></xsl:when>
      <xsl:when test="parent::tei:titlePage or parent::tei:front"><p class="date"><xsl:copy-of select="$data"/></p></xsl:when>
      <xsl:otherwise><xsl:copy-of select="$data"/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Compact Roman ordinal dates have a plain-text title, independent of HTML markup. -->
  <xsl:template match="tei:date | tei:docDate | tei:origDate" mode="title">
    <xsl:variable name="value"><xsl:call-template name="date-value"/></xsl:variable>
    <xsl:choose>
      <xsl:when test="$value != '' and substring($value, string-length($value)) = 'e'
        and translate(substring($value, 1, string-length($value) - 1), 'IVXLCDM', '') = ''
        and translate(normalize-space(.), 'ivxlcdmEᵉ', 'IVXLCDMee') = $value">
        <xsl:value-of select="concat(substring($value, 1, string-length($value) - 1), 'ᵉ')"/>
      </xsl:when>
      <xsl:otherwise><xsl:apply-templates mode="title"/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Title extraction must not duplicate the lexical annotation. -->
  <xsl:template match="tei:num" mode="title"><xsl:apply-templates mode="title"/></xsl:template>

  <!-- An explicitly normalized quantity and unit form one lexical value. -->
  <xsl:template match="tei:measure[@quantity]">
    <xsl:call-template name="semantic-data">
      <xsl:with-param name="value" select="normalize-space(concat(@quantity, ' ', @unit))"/>
    </xsl:call-template>
  </xsl:template>

  <!-- <w>, word, avec possible définition -->
  <xsl:template match="tei:w">

    <xsl:variable name="value">
      <xsl:choose>
        <xsl:when test="normalize-space(@lemma) != ''"><xsl:value-of select="normalize-space(@lemma)"/></xsl:when>
        <xsl:otherwise><xsl:value-of select="normalize-space(@norm)"/></xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:variable name="def" select="key('id', substring(@lemmaRef, 2))"/>
    <xsl:variable name="lastW" select="preceding-sibling::tei:w[1]"/>
    <xsl:variable name="lastChar" select="substring($lastW, string-length($lastW))"/>
    <xsl:choose>
      <!--  Particulier à MontFerrand, à sortir ? -->
      <xsl:when test="$def">
        <a>
          <xsl:call-template name="atts"/>
          <xsl:call-template name="linking"/>
          <xsl:attribute name="title">
            <xsl:for-each select="$def/ancestor-or-self::tei:entry[1]//tei:def">
              <xsl:value-of select="normalize-space(.)"/>
              <xsl:choose>
                <xsl:when test="position() != last()"> ; </xsl:when>
                <xsl:otherwise>.</xsl:otherwise>
              </xsl:choose>
            </xsl:for-each>
          </xsl:attribute>
          <xsl:call-template name="semantic-data">
            <xsl:with-param name="value" select="$value"/>
            <xsl:with-param name="attributes" select="not($def) and $value != ''"/>
          </xsl:call-template>
        </a>
      </xsl:when>
      <!-- french PUNCT ? -->
      <xsl:when test="string-length(.)=1 and contains(';:?!»', .)">
        <xsl:text> </xsl:text>
        <xsl:value-of select="."/>
      </xsl:when>
      <xsl:when test="string-length(.)=1 and contains('),.', .)">
        <xsl:value-of select="."/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:variable name="pos">
          <xsl:number/>
        </xsl:variable>
        <xsl:if test="$pos!=1 and $lastChar!='’' and $lastChar!=$apos">
          <xsl:text> </xsl:text>
        </xsl:if>
        <xsl:call-template name="semantic-data">
            <xsl:with-param name="value" select="$value"/>
            <xsl:with-param name="attributes" select="not($def) and $value != ''"/>
          </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Termes with possible normal form -->
  <xsl:template match="tei:addName | tei:affiliation | tei:author | tei:authority | tei:country | tei:foreign | tei:forename | tei:genName | tei:geogFeat | tei:geogName | tei:name | tei:origPlace | tei:orgName | tei:persName | tei:placeName | tei:repository | tei:roleName | tei:rs | tei:settlement | tei:surname | tei:term | tei:tech">

    <xsl:variable name="value" select="normalize-space(@key)"/>
    <xsl:choose>
      <!-- empty -->
      <xsl:when test="normalize-space(.) = ''">
        <xsl:apply-templates/>
      </xsl:when>
      <!-- ?? name as a margin note ? But what is in flow ? -->
      <xsl:when test="@ref or @xml:base">
        <a>
          <!-- Resolve the link explicitly on the anchor. -->
          <xsl:call-template name="atts">
            <xsl:with-param name="id">
              <xsl:call-template name="id"/>
            </xsl:with-param>
            <xsl:with-param name="style">
              <xsl:choose>
                <xsl:when test="self::tei:surname">font-variant:small-caps;</xsl:when>
                <xsl:otherwise>
                  <xsl:value-of select="@style"/>
                </xsl:otherwise>
              </xsl:choose>
            </xsl:with-param>
          </xsl:call-template>
          <xsl:call-template name="linking"/>
          <!-- Make an exception here for @xml:base ? -->
          <xsl:choose>
            <xsl:when test="self::tei:persName">
              <xsl:attribute name="property">dbo:person</xsl:attribute>
            </xsl:when>
            <xsl:when test="self::tei:placeName">
              <xsl:attribute name="property">dbo:place</xsl:attribute>
            </xsl:when>
          </xsl:choose>
          <xsl:call-template name="semantic-data">
            <xsl:with-param name="value" select="$value"/>
            <xsl:with-param name="attributes" select="false()"/>
          </xsl:call-template>
        </a>
      </xsl:when>
      <xsl:when test="$value != ''">
        <xsl:call-template name="semantic-data">
          <xsl:with-param name="value" select="$value"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:variable name="name">
        <xsl:choose>
          <xsl:when test="@type = 'taxon'">i</xsl:when>
          <xsl:when test="@xml:lang">i</xsl:when>
          <xsl:otherwise>span</xsl:otherwise>
        </xsl:choose>
        </xsl:variable>
        <xsl:element name="{$name}">
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </xsl:element>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Default, content from <index> is supposed to not be displayed -->
  <xsl:template match="tei:index"/>

  <!-- ========================================================
       09. Mathematics
       Inline and block formulas.
       ======================================================== -->

  <!-- Render mathematics according to the shared inline/block classification. -->
  <xsl:template match="tei:formula">
    <xsl:variable name="inline">
      <xsl:call-template name="tei:isInline"/>
    </xsl:variable>
    <xsl:variable name="el">
      <xsl:choose>
        <xsl:when test="$inline != ''">span</xsl:when>
        <xsl:otherwise>p</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </xsl:element>
  </xsl:template>

  <!-- ========================================================
       10. Pagination and spacing
       Page, column and line breaks, milestones and spaces.
       ======================================================== -->

  <!-- Page break in titlePage, something to do, don't know what for now -->
  <xsl:template match="tei:titlePage/tei:pb"/>

  <!-- Page break, outside the DOM flow to not pertubate searching -->
  <xsl:template match="tei:pb" name="pb">
    <xsl:variable name="norm" select="normalize-space(@n)"/>
    <xsl:variable name="text">
      <xsl:choose>
        <xsl:when test="starts-with(@ed, 'frantext')"/>
        <xsl:when test="$norm = ''"/>
        <xsl:when test="contains('[({', substring($norm, 1,1))">
          <xsl:value-of select="$norm"/>
        </xsl:when>
        <xsl:when test="@ana">[<xsl:value-of select="@ana"/>]</xsl:when>
        <xsl:when test="@ed">[<xsl:value-of select="@n"/>]</xsl:when>
        <!-- number display as a page -->
        <xsl:when test="@n != ''  and contains('0123456789IVXDCM', substring(@n,1,1))">[p. <xsl:value-of select="@n"/>]</xsl:when>
        <xsl:otherwise>[<xsl:value-of select="@n"/>]</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:variable name="class">
      <xsl:text>pb</xsl:text>
      <xsl:if test="@ed">
        <xsl:text> ed </xsl:text>
        <xsl:value-of select="@ed"/>
      </xsl:if>
      <xsl:if test="@facs">
        <xsl:text> facs</xsl:text>
      </xsl:if>
    </xsl:variable>
    <xsl:variable name="id">
      <xsl:call-template name="id"/>
    </xsl:variable>
    <!-- test if inside mixed content, before adding a space, to keep automatic indent  -->
    <xsl:variable name="mixed" select="../text()[normalize-space(.) != '']"/>
    <xsl:if test="$mixed != ''">
      <xsl:value-of select="$lf"/>
    </xsl:if>
    <xsl:choose>
      <xsl:when test="normalize-space(@n) = ''"/>
      <xsl:when test="$text =''"/>
      <xsl:otherwise>
        <xsl:if test="$mixed != ''">
          <xsl:value-of select="$lf"/>
        </xsl:if>
        <a class="{normalize-space($class)}" role="doc-pagebreak" data-n="{@n}" aria-label="{$text}">
          <xsl:choose>
            <!-- @xml:base ? -->
            <xsl:when test="@facs">
              <xsl:attribute name="href">
                <xsl:if test="not(starts-with(@facs, 'http')) and /*/@xml:base">
                  <xsl:value-of select="/*/@xml:base"/>
                </xsl:if>
                <xsl:value-of select="@facs"/>
              </xsl:attribute>
            </xsl:when>
            <xsl:when test="$id != ''">
              <xsl:attribute name="href">
                <xsl:text>#</xsl:text>
                <xsl:value-of select="$id"/>
              </xsl:attribute>
            </xsl:when>
          </xsl:choose>
          <xsl:if test="$id != ''">
            <xsl:attribute name="id">
              <xsl:value-of select="$id"/>
            </xsl:attribute>
          </xsl:if>
          <xsl:value-of select="' '"/>
        </a>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- colomn break -->
  <xsl:template match="tei:cb" name="cb">
    <!--
    <xsl:if test="@n and @n != ''">
      <i class="cb"> (<xsl:value-of select="@n"/>) </i>
    </xsl:if>
    --> </xsl:template>

  <!-- line breaks -->
  <xsl:template match="tei:lb">
    <xsl:choose>
      <xsl:when test="parent::tei:l">
        <span class="lb">
          <br/>
        </span>
      </xsl:when>
      <xsl:when test="@n">
        <xsl:text>&#10;</xsl:text>
        <small class="l">
          <br/>
          [l. <xsl:value-of select="@n"/>]  </small>
      </xsl:when>
      <xsl:otherwise>
        <br>
          <xsl:call-template name="atts"/>
        </br>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- folios, or rules -->
  <xsl:template match="tei:milestone">
    <xsl:choose>
      <xsl:when test="@unit='hr' or @unit='rule'">
        <hr>
          <xsl:call-template name="atts"/>
        </hr>
      </xsl:when>
      <xsl:when test="@unit='folio'">
        <small class="pb folio">
          <xsl:text>f. </xsl:text>
          <xsl:value-of select="@n"/>
        </small>
      </xsl:when>
      <xsl:when test="@n">
        <small class="milestone no">
          <xsl:value-of select="@n"/>
          <xsl:text>. </xsl:text>
        </small>
      </xsl:when>
      <xsl:when test="@ed">
        <xsl:text> </xsl:text>
        <small class="milestone ed">
          <xsl:text>(</xsl:text>
          <xsl:value-of select="@ed"/>
          <xsl:text>)</xsl:text>
        </small>
        <xsl:text> </xsl:text>
      </xsl:when>
      <xsl:otherwise/>
    </xsl:choose>
  </xsl:template>

  <!-- Spaces vertical or horizontal -->
  <xsl:template match="tei:space">
    <xsl:variable name="inline">
      <xsl:call-template name="tei:isInline"/>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="text() != ''">
        <samp>
          <xsl:call-template name="atts"/>
          <xsl:value-of select="substring($nbsp, 1, string-length(.))"/>
        </samp>
      </xsl:when>
      <xsl:when test="@extent">
        <samp class="space" style="{@extent}"/>
      </xsl:when>
      <xsl:when test="@unit = 'chars'">
        <samp>
          <xsl:call-template name="atts"/>
          <xsl:value-of select="substring($nbsp, 1, @quantity)"/>
        </samp>
      </xsl:when>
      <xsl:when test="$inline = ''">
        <br class="space {@unit}{@quantity}"/>
      </xsl:when>
      <xsl:otherwise>
        <samp class="space" style="width:2em;">    </samp>
      </xsl:otherwise>
    </xsl:choose>
    <xsl:apply-templates/>
  </xsl:template>

  <!-- ========================================================
       11. Links and illustrations
       References, anchors, graphics, figures and captions.
       ======================================================== -->

  <xsl:template match="tei:ref">

    <xsl:variable name="html">
      <xsl:apply-templates/>
    </xsl:variable>
    <xsl:choose>
      <!-- bad link pb, seen in notes -->
      <xsl:when test="normalize-space($html) = ''"/>
      <xsl:otherwise>
        <a>
          <xsl:call-template name="atts">
            <xsl:with-param name="rend">
              <xsl:value-of select="@rend"/>
              <xsl:if test="starts-with(@target, 'http')"> external</xsl:if>
            </xsl:with-param>
          </xsl:call-template>
          <xsl:call-template name="linking"/>
          <xsl:copy-of select="$html"/>
        </a>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Ancre -->
  <xsl:template match="tei:anchor">
    <!-- empty char, hack for some readers -->
    <a id="{@xml:id}">&#x200c;</a>
  </xsl:template>

  <!-- email -->
  <xsl:template match="tei:email">
    <!-- Use a normal mailto link without JavaScript. -->
    <xsl:text>&lt;</xsl:text>
    <a href="mailto:{normalize-space(.)}">
      <xsl:call-template name="atts"/>
      <xsl:text>‌</xsl:text>
      <xsl:value-of select="substring-before(., '@')"/>
      <xsl:text>‌</xsl:text>
      <xsl:text>＠</xsl:text>
      <xsl:text>‌</xsl:text>
      <xsl:value-of select="substring-after(., '@')"/>
      <xsl:text>‌</xsl:text>
    </a>
    <xsl:text>&gt;</xsl:text>
  </xsl:template>

  <!-- Pointeur sans label -->
  <xsl:template match="tei:ptr">
    <a>
      <xsl:call-template name="atts"/>
      <xsl:call-template name="linking"/>
      <xsl:value-of select="@target"/>
    </a>
  </xsl:template>

  <!-- Quelque chose à faire ?

<figure>
  <graphic url="../../../../elec/conferences/src/knoch-mund/olgiati.png"/>
  <head>© Mirta Olgiati</head>
</figure>

<figure class="right">
  <a href="ferri/grande/Ill_2_Grillando.jpg"><img src="ferri/petite/Ill_2_Grillando.jpg" height="155" width="250"></a>
  <figcaption style="width: 250px;">
    <a href="ferri/grande/Ill_2_Grillando.jpg"><img src="theme/img/agrandir.png" title="agrandir"></a>
    [ill. 1] Paolo Grillando, Tractat[um] de hereticis et sortilegijs…, Lyon, 1536 [page de titre]. Cornell Library, Division of Rare Books and Manuscripts, Witchcraft BF1565 G85 1536.
    </figcaption>
</figure>

  -->
  <xsl:template match="tei:figure | tei:facsimile">

    <figure>
      <xsl:call-template name="atts">
        <xsl:with-param name="id">
          <xsl:call-template name="id"/>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:apply-templates/>
    </figure>
  </xsl:template>

  <xsl:template match="tei:figure/tei:figDesc | tei:figure/tei:desc | tei:figure/tei:head">

    <xsl:choose>
      <xsl:when test=".=''"/>
      <xsl:otherwise>
        <figcaption>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </figcaption>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Images, TODO @alt -->
  <xsl:template match="tei:graphic">
    <xsl:variable name="id">
      <xsl:call-template name="id"/>
    </xsl:variable>
    <img alt="{normalize-space(.)}" id="{$id}" src="{$images}{@url}">
      <xsl:if test="@style|@scale">
        <xsl:variable name="style">
          <xsl:if test="@scale &gt; 0 and @scale &lt; 1">
            <xsl:text>width: </xsl:text>
            <xsl:value-of select="floor(@scale * 100)"/>
            <xsl:text>%; </xsl:text>
          </xsl:if>
          <xsl:value-of select="@style"/>
        </xsl:variable>
        <xsl:attribute name="style">
          <xsl:value-of select="normalize-space($style)"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:if test="@rend">
        <xsl:attribute name="class">
          <xsl:value-of select="@rend"/>
        </xsl:attribute>
      </xsl:if>
    </img>
  </xsl:template>

  <!-- ========================================================
       12. Bibliography and manuscript descriptions
       Bibliographical structures, identifiers, witnesses and responsibility statements.
       ======================================================== -->

  <!-- Pseudo-listes  -->
  <xsl:template match="tei:respStmt">

    <div>
      <xsl:call-template name="atts"/>
      <xsl:if test="*/@from|*/@to">
        <xsl:text>(</xsl:text>
        <xsl:value-of select="*/@from"/>
        <xsl:text> — </xsl:text>
        <xsl:value-of select="*/@to"/>
        <xsl:text>) </xsl:text>
      </xsl:if>
      <xsl:for-each select="*">
        <xsl:apply-templates select="."/>
        <xsl:choose>
          <xsl:when test="position() = last()">
            <xsl:call-template name="dot"/>
          </xsl:when>
          <xsl:when test="position()=1 and following-sibling::*"> : </xsl:when>
          <xsl:otherwise> ; </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </div>
  </xsl:template>

  <xsl:template match="tei:resp">

    <xsl:apply-templates/>
  </xsl:template>

  <xsl:template match="tei:biblFull | tei:biblStruct | tei:msDesc | tei:msPart | tei:witness">

    <xsl:variable name="el">
      <xsl:choose>
        <!-- Référence bibliographique affichée comme bloc -->
        <xsl:when test="parent::tei:accMat or parent::tei:cit or parent::tei:div or parent::tei:div0 or parent::tei:div1 or parent::tei:div2 or parent::tei:div3 or parent::tei:div4 or parent::tei:div5 or parent::tei:div6 or parent::tei:div7 or parent::tei:epigraph">p</xsl:when>
        <xsl:when test="parent::tei:listWit or parent::tei:listBibl">li</xsl:when>
        <xsl:otherwise>span</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
      <xsl:call-template name="atts"/>
      <xsl:if test="@n">
        <small class="no">
          <xsl:value-of select="@n"/>
        </small>
        <xsl:text> </xsl:text>
      </xsl:if>
      <xsl:if test="@xml:id">
        <i>
          <xsl:call-template name="witid"/>
        </i>
        <xsl:text> </xsl:text>
      </xsl:if>
      <xsl:choose>
        <xsl:when test="self::tei:biblStruct">
          <xsl:for-each select="*">
            <xsl:apply-templates select="."/>
            <xsl:choose>
              <xsl:when test="position()=last()">.</xsl:when>
              <xsl:otherwise>. </xsl:otherwise>
            </xsl:choose>
          </xsl:for-each>
        </xsl:when>
        <xsl:otherwise>
          <xsl:apply-templates/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:element>
  </xsl:template>

  <!-- Manuscript ou imprimé, notamment appelé comme témoin -->
  <xsl:template match="tei:msDesc | tei:bibl" mode="a">
    <a class="{local-name()}">
      <xsl:attribute name="href">
        <xsl:call-template name="href"/>
      </xsl:attribute>
      <xsl:variable name="title">
        <xsl:apply-templates/>
      </xsl:variable>
      <xsl:attribute name="title">
        <xsl:value-of select="normalize-space($title)"/>
      </xsl:attribute>
      <xsl:choose>
        <xsl:when test="@xml:id">
          <xsl:call-template name="witid"/>
        </xsl:when>
      </xsl:choose>
    </a>
  </xsl:template>

  <!-- Présentation d'identifiants de témoins -->
  <xsl:template name="witid">
    <xsl:param name="s" select="@xml:id"/>
    <xsl:choose>
      <xsl:when test="normalize-space($s)=''"/>
      <xsl:when test="contains($s, '_') or contains($s, '.')">
        <xsl:value-of select="."/>
      </xsl:when>
      <!-- Si patron normalisé d'identifiant pour édition -->
      <xsl:when test="starts-with($s, 'ed') and translate(substring($s,3), '0123456789 ', '')=''">
        <xsl:text>éd. </xsl:text>
        <xsl:value-of select="normalize-space(substring($s,3))"/>
      </xsl:when>
      <xsl:when test="translate(substring($s, 1, 1), 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz', '') =''">
        <xsl:value-of select="substring($s, 1, 1)"/>
        <xsl:call-template name="witid">
          <xsl:with-param name="s" select="substring($s, 2)"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <sup>
          <xsl:value-of select="$s"/>
        </sup>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="tei:title">

    <xsl:choose>
      <xsl:when test="@ref">
        <!-- ?? resolve links ? -->
        <a>
          <xsl:call-template name="atts"/>
          <xsl:call-template name="linking"/>
          <xsl:apply-templates/>
        </a>
      </xsl:when>
      <xsl:otherwise>
        <cite>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </cite>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- titre avec une URI pas loin -->
  <xsl:template match="tei:title[../tei:idno[@type='URI']]">

    <a href="{../tei:idno[@type='URI']}">
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </a>
  </xsl:template>

  <!-- na pas sortir l'URI -->
  <xsl:template match="tei:idno[@type='URI'][../tei:title]" priority="5"/>

  <!-- identifiant bibliographique -->
  <xsl:template match="tei:idno | tei:altIdentifier">

    <xsl:choose>
      <xsl:when test="starts-with(normalize-space(.), 'http')">
        <a>
          <xsl:call-template name="atts"/>
          <xsl:attribute name="href">
            <xsl:value-of select="normalize-space(.)"/>
          </xsl:attribute>
          <xsl:choose>
            <xsl:when test="@type and @type != 'URI'">
              <xsl:value-of select="@type"/>
            </xsl:when>
            <xsl:otherwise>
              <xsl:apply-templates/>
            </xsl:otherwise>
          </xsl:choose>
        </a>
      </xsl:when>
      <xsl:otherwise>
        <span>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </span>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="tei:biblScope | tei:collation | tei:collection | tei:dim | tei:docAuthor | tei:editor | tei:edition | tei:extent | tei:funder | tei:publisher | tei:stamp | tei:biblFull/tei:titleStmt/tei:title">

    <xsl:variable name="element">
      <xsl:choose>
        <xsl:when test="parent::tei:titlePage">p</xsl:when>
        <xsl:when test="parent::tei:front">p</xsl:when>
        <xsl:when test="parent::tei:div">p</xsl:when>
        <xsl:otherwise>span</xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:element name="{$element}">
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </xsl:element>
  </xsl:template>

  <!-- generic div -->
  <xsl:template match="tei:accMat | tei:additional | tei:additions | tei:addrLine | tei:adminInfo | tei:binding | tei:bindingDesc | tei:closer | tei:condition | tei:equiv | tei:history | tei:licence | tei:listRef | tei:objectDesc | tei:origin | tei:provenance | tei:physDesc | tei:biblFull/tei:publicationStmt | tei:source | tei:speaker | tei:support | tei:supportDesc | tei:surrogates | tei:biblFull/tei:titleStmt" name="div">

    <xsl:param name="el">
      <xsl:choose>
        <xsl:when test="self::tei:speaker">p</xsl:when>
        <xsl:otherwise>div</xsl:otherwise>
      </xsl:choose>
    </xsl:param>
    <xsl:if test="normalize-space(.) != ''">
      <xsl:element name="{$el}" namespace="http://www.w3.org/1999/xhtml">
        <xsl:call-template name="atts"/>
        <xsl:apply-templates/>
      </xsl:element>
    </xsl:if>
  </xsl:template>

  <xsl:template match="tei:handDesc">

    <ul>
      <xsl:for-each select="*">
        <li>
          <xsl:call-template name="atts"/>
          <xsl:if test="@xml:id">
            <small class="id">[<xsl:value-of select="@xml:id"/>]</small>
            <xsl:text> </xsl:text>
          </xsl:if>
          <xsl:apply-templates/>
        </li>
      </xsl:for-each>
    </ul>
  </xsl:template>

  <xsl:template match="tei:dimensions">

    <span>
      <xsl:call-template name="atts"/>
      <xsl:for-each select="*">
        <xsl:apply-templates select="."/>
        <xsl:choose>
          <xsl:when test="position() =last()"/>
          <xsl:otherwise> x </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
      <xsl:if test="@unit">
        <xsl:text> </xsl:text>
        <xsl:value-of select="@unit"/>
      </xsl:if>
      <xsl:text>.</xsl:text>
    </span>
  </xsl:template>

  <xsl:template match="tei:layout">

    <div>
      <xsl:call-template name="atts"/>
      <xsl:if test="@writtenLines">
        <xsl:attribute name="data-written-lines">
          <xsl:value-of select="@writtenLines"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:if test="@ruledLines">
        <xsl:attribute name="data-ruled-lines">
          <xsl:value-of select="@ruledLines"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:if test="@columns">
        <xsl:attribute name="data-columns">
          <xsl:value-of select="@columns"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:variable name="text">
        <xsl:apply-templates/>
      </xsl:variable>
      <xsl:copy-of select="$text"/>
      <xsl:if test="translate(substring(normalize-space($text), string-length(normalize-space($text))), '.?!', '') != ''">.</xsl:if>
    </div>
  </xsl:template>

  <!-- Go through -->
  <xsl:template match="tei:analytic | tei:g| tei:height | tei:layoutDesc | tei:monogr | tei:pc | tei:width">

    <xsl:apply-templates/>
  </xsl:template>

  <xsl:template match="tei:msIdentifier">

    <span>
      <xsl:call-template name="atts"/>
      <xsl:for-each select="*">
        <xsl:apply-templates select="."/>
        <xsl:choose>
          <xsl:when test="position() = last()">. </xsl:when>
          <xsl:otherwise>
            <xsl:text>, </xsl:text>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </span>
  </xsl:template>

  <!-- Indication du témoin édité (mention "D'après...") -->
  <xsl:template match="tei:witness[@ana='edited']" mode="according">
    <div class="according">
      <xsl:text>D'après </xsl:text>
      <xsl:value-of select="@n"/>
      <xsl:text>.</xsl:text>
    </div>
  </xsl:template>

  <!-- Affichage de n° de témoin -->
  <xsl:template match="tei:witness" mode="a">
    <a class="wit">
      <xsl:attribute name="href">
        <xsl:call-template name="href"/>
      </xsl:attribute>
      <xsl:attribute name="title">
        <xsl:value-of select="normalize-space(.)"/>
      </xsl:attribute>
      <xsl:choose>
        <xsl:when test="tei:label">
          <xsl:apply-templates select="tei:label/node()"/>
        </xsl:when>
        <xsl:when test="@n">
          <xsl:value-of select="@n"/>
        </xsl:when>
        <xsl:when test="@xml:id">
          <xsl:value-of select="@xml:id"/>
        </xsl:when>
      </xsl:choose>
    </a>
  </xsl:template>

  <!-- Lien vers un groupe de témoins -->
  <xsl:template match="tei:listWit" mode="a">
    <a class="wit">
      <xsl:attribute name="href">
        <xsl:call-template name="href"/>
      </xsl:attribute>
      <xsl:for-each select="tei:witness">
        <xsl:variable name="label">
          <xsl:apply-templates select="."/>
        </xsl:variable>
        <xsl:value-of select="$label"/>
        <xsl:choose>
          <xsl:when test="position() = last()">.</xsl:when>
          <xsl:otherwise>, </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </a>
  </xsl:template>

  <xsl:template match="tei:biblStruct" mode="year">
    <xsl:variable name="year">
      <xsl:choose>
        <xsl:when test="tei:analytic/tei:date">
          <xsl:apply-templates mode="year" select="tei:analytic/tei:date"/>
        </xsl:when>
        <xsl:when test="tei:monogr/tei:imprint/tei:date">
          <xsl:apply-templates mode="year" select="tei:monogr/tei:imprint/tei:date"/>
        </xsl:when>
      </xsl:choose>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="$year != ''">
        <data class="biblStruct year" value="{$year}">
          <xsl:text>(</xsl:text>
          <xsl:value-of select="$year"/>
          <xsl:text>)</xsl:text>
        </data>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <!-- ========================================================
       13. Editorial interventions
       Corrections in the source text.
       ======================================================== -->

  <!-- Cross without a trace? -->
  <xsl:template match="tei:corr">

    <xsl:choose>
      <xsl:when test="not(../tei:w)"/>
      <xsl:when test="preceding-sibling::*[1][self::tei:w]">
        <xsl:text> </xsl:text>
      </xsl:when>
    </xsl:choose>
    <xsl:apply-templates/>
  </xsl:template>

  <!-- ========================================================
       14. TEI and XML documentation
       Element specifications, preformatted examples and XML tag notation.
       ======================================================== -->

  <xsl:template match="tei:elementSpec">

    <article role="article">
      <xsl:call-template name="atts">
        <xsl:with-param name="id">
          <xsl:call-template name="id"/>
        </xsl:with-param>
      </xsl:call-template>
      <h1>
        <xsl:text>&lt;</xsl:text>
        <xsl:value-of select="@ident"/>
        <xsl:text>&gt;</xsl:text>
      </h1>
      <xsl:apply-templates select="node()"/>
    </article>
  </xsl:template>

  <!-- Ne pas sortir les saut de ligne dans du texte préformaté -->
  <xsl:template match="tei:eg/tei:lb"/>

  <!-- Preformated text -->
  <xsl:template match="tei:eg">

    <pre>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </pre>
  </xsl:template>

  <!-- <gi>, nom d’un élément -->
  <!-- ajout de < et > pas assez robuste en CSS pour utiliser template span -->
  <xsl:template match="tei:gi">

    <code>
      <xsl:text>&lt;</xsl:text>
      <xsl:apply-templates/>
      <xsl:text>&gt;</xsl:text>
    </code>
  </xsl:template>

  <!-- XML sample -->
  <xsl:template match="eg:egXML">

    <xsl:choose>
      <xsl:when test="*">
        <div class="xml">
          <xsl:apply-templates mode="xml2html"/>
        </div>
      </xsl:when>
      <xsl:otherwise>
        <pre class="prettyprint linenums">
          <code class="language-xml">
            <xsl:apply-templates/>
          </code>
        </pre>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!--
    use the @scheme for a link ? TEI, Docbook…

    -->
  <xsl:template match="tei:tag">

    <code class="language-xml prettyprint">
      <xsl:choose>
        <xsl:when test="@type='start'">&lt;</xsl:when>
        <xsl:when test="@type='end'">&lt;/</xsl:when>
        <xsl:when test="@type='empty'">&lt;</xsl:when>
        <xsl:when test="@type='pi'">&lt;?</xsl:when>
        <xsl:when test="@type='comment'">&lt;!--</xsl:when>
        <xsl:when test="@type='cdata'">&lt;![CDATA[</xsl:when>
      </xsl:choose>
      <xsl:apply-templates/>
      <xsl:choose>
        <xsl:when test="@type='start'">&gt;</xsl:when>
        <xsl:when test="@type='end'">&gt;</xsl:when>
        <xsl:when test="@type='empty'">/&gt;</xsl:when>
        <xsl:when test="@type='pi'">?&gt;</xsl:when>
        <xsl:when test="@type='comment'">--&gt;</xsl:when>
        <xsl:when test="@type='cdata'">]]&gt;</xsl:when>
      </xsl:choose>
    </code>
  </xsl:template>

  <!-- ========================================================
       15. Citation metadata
       Highwire metadata and helpers for bibliographical page ranges.
       ======================================================== -->

  <!-- Entry point. Apply with mode="citation" on a tei:biblStruct from inside
       the page <head> to emit its Highwire citation_* block. -->
  <xsl:template match="tei:biblStruct" mode="citation">
    <xsl:variable name="title"
      select="tei:analytic/tei:title | tei:monogr/tei:title[@level='m']"/>
    <xsl:variable name="container"
      select="tei:monogr/tei:title[@level='j'] | tei:monogr/tei:title[@level='m']"/>
    <xsl:variable name="lang"
      select="tei:analytic/@xml:lang | tei:monogr/@xml:lang"/>
    <xsl:variable name="url">
      <xsl:choose>
        <xsl:when test=".//tei:ptr/@target">
          <xsl:value-of select="(.//tei:ptr/@target)[1]"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:value-of
            select="concat('https://unige.ch/piaget/', .//tei:idno[@type='callNumber'])"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_title'"/>
      <xsl:with-param name="content" select="$title"/>
    </xsl:call-template>
    
    <xsl:choose>
      <xsl:when test="tei:analytic/tei:author">
        <xsl:apply-templates select="tei:analytic/tei:author" mode="citation"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="tei:monogr/tei:author" mode="citation"/>
      </xsl:otherwise>
    </xsl:choose>
    
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_publication_date'"/>
      <xsl:with-param name="content" select="tei:monogr/tei:imprint/tei:date/@when"/>
    </xsl:call-template>
    
    <xsl:choose>
      <xsl:when test="@type = 'book' or @type = 'report'"/>
      <xsl:when test="@type = 'conferencePaper'">
        <xsl:call-template name="meta">
          <xsl:with-param name="name" select="'citation_conference_title'"/>
          <xsl:with-param name="content" select="$container"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:when test="@type = 'bookSection' or @type = 'encyclopediaArticle'">
        <xsl:call-template name="meta">
          <xsl:with-param name="name" select="'citation_inbook_title'"/>
          <xsl:with-param name="content" select="$container"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:call-template name="meta">
          <xsl:with-param name="name" select="'citation_journal_title'"/>
          <xsl:with-param name="content" select="$container"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
    
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_volume'"/>
      <xsl:with-param name="content"
        select="tei:monogr/tei:imprint/tei:biblScope[@unit='volume']"/>
    </xsl:call-template>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_issue'"/>
      <xsl:with-param name="content"
        select="tei:monogr/tei:imprint/tei:biblScope[@unit='issue']"/>
    </xsl:call-template>
    <xsl:if test="tei:monogr/tei:imprint/tei:biblScope[@unit='page']">
      <xsl:call-template name="citation-pages">
        <xsl:with-param name="pages"
          select="tei:monogr/tei:imprint/tei:biblScope[@unit='page']"/>
      </xsl:call-template>
    </xsl:if>
    
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_publisher'"/>
      <xsl:with-param name="content" select="tei:monogr/tei:imprint/tei:publisher"/>
    </xsl:call-template>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_isbn'"/>
      <xsl:with-param name="content" select=".//tei:idno[@type='ISBN']"/>
    </xsl:call-template>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_issn'"/>
      <xsl:with-param name="content" select=".//tei:idno[@type='ISSN']"/>
    </xsl:call-template>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_doi'"/>
      <xsl:with-param name="content" select=".//tei:idno[@type='DOI']"/>
    </xsl:call-template>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_language'"/>
      <xsl:with-param name="content" select="$lang"/>
    </xsl:call-template>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_fulltext_html_url'"/>
      <xsl:with-param name="content" select="$url"/>
    </xsl:call-template>
  </xsl:template>

  <!-- Returns the substring following the last occurrence of $delim. -->
  <xsl:template name="after-last">
    <xsl:param name="string"/>
    <xsl:param name="delim"/>
    <xsl:choose>
      <xsl:when test="contains($string, $delim)">
        <xsl:call-template name="after-last">
          <xsl:with-param name="string" select="substring-after($string, $delim)"/>
          <xsl:with-param name="delim" select="$delim"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:value-of select="$string"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Emits citation_firstpage, plus citation_lastpage when a range is present.
       Copes with a single page ("36"), a range ("311-332") and multi-segment
       values ("30-32, 40, 46-47", from which it takes 30 and 47). -->
  <xsl:template name="citation-pages">
    <xsl:param name="pages"/>
    <xsl:variable name="p" select="normalize-space($pages)"/>
    <xsl:variable name="first">
      <xsl:choose>
        <xsl:when test="contains($p, '-')">
          <xsl:value-of select="normalize-space(substring-before($p, '-'))"/>
        </xsl:when>
        <xsl:when test="contains($p, ',')">
          <xsl:value-of select="normalize-space(substring-before($p, ','))"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:value-of select="$p"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_firstpage'"/>
      <xsl:with-param name="content" select="$first"/>
    </xsl:call-template>
    <xsl:if test="contains($p, '-')">
      <xsl:variable name="last">
        <xsl:call-template name="after-last">
          <xsl:with-param name="string" select="$p"/>
          <xsl:with-param name="delim" select="'-'"/>
        </xsl:call-template>
      </xsl:variable>
      <xsl:call-template name="meta">
        <xsl:with-param name="name" select="'citation_lastpage'"/>
        <xsl:with-param name="content" select="$last"/>
      </xsl:call-template>
    </xsl:if>
  </xsl:template>

  <!-- Writes one <meta name=… content=…/>, but only when the normalised content
       is non-empty, so absent fields (ISSN, DOI, most volumes…) yield no tag. -->
  <xsl:template name="meta">
    <xsl:param name="name"/>
    <xsl:param name="content"/>
    <xsl:if test="normalize-space($content) != ''">
      <meta name="{$name}" content="{normalize-space($content)}"/>
    </xsl:if>
  </xsl:template>

  <!-- One citation_author per TEI author, formatted "Surname, Forename".
       respStmt contributors and translators are deliberately not emitted. -->
  <xsl:template match="tei:author" mode="citation">
    <xsl:call-template name="meta">
      <xsl:with-param name="name" select="'citation_author'"/>
      <xsl:with-param name="content">
        <xsl:choose>
          <xsl:when test="tei:forename">
            <xsl:value-of select="concat(tei:surname, ', ', tei:forename)"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:value-of select="tei:surname"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:with-param>
    </xsl:call-template>
  </xsl:template>
</xsl:transform>
