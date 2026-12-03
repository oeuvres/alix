<?xml version="1.0" encoding="UTF-8"?>
<!-- To index TEI files in lucene with Alix LGPL http://www.gnu.org/licenses/lgpl.html 
  © 2022 Frederic.Glorieux@fictif.org & unige.ch
  © 2019 Frederic.Glorieux@fictif.org & Opteos
-->
<xsl:transform version="1.0" 
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
  xmlns="http://www.w3.org/1999/xhtml" 
  xmlns:h="http://www.w3.org/1999/xhtml" 
  xmlns:alix="https://github.com/oeuvres/alix/ns"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  exclude-result-prefixes="h tei" 
  xmlns:exslt="http://exslt.org/common"
  xmlns:saxon="http://saxon.sf.net/" 
  extension-element-prefixes="exslt saxon"
  >
  <xsl:include href="tei_html/tei_flow_html.xsl"/>
  <xsl:include href="tei_html/tei_toc_html.xsl"/>
  <xsl:include href="tei_html/tei_notes_html.xsl"/>
  <!-- keep xml indent or toc will be… compact -->
  <xsl:output indent="yes" encoding="UTF-8" method="xml" omit-xml-declaration="yes"
    suppress-indentation="
    h:p h:span h:a h:abbr h:em h:i h:b h:strong
    h:small h:data h:code h:sub h:sup
    h:h1 h:h2 h:h3 h:h4 h:h5 h:h6
    h:td h:th h:dt h:dd
    "
  />
  <!-- chapter split policy -->
  <xsl:key name="split" match="
    tei:*[self::tei:div or self::tei:div1 or self::tei:div2][normalize-space(.) != ''][@type][
    contains(@type, 'article')
    or contains(@type, 'chapter')
    or contains(@subtype, 'split')
    or contains(@type, 'act')
    or contains(@type, 'poem')
    or contains(@type, 'letter')
    ]
    | tei:group/tei:text
    " use="generate-id(.)"/>
  <!-- For links in TOC -->
  <xsl:variable name="split" select=".//tei:div[key('split', generate-id())]"/>
  <xsl:variable name="idHigh"
    select="/*/tei:teiHeader/tei:encodingDesc/tei:refsDecl/tei:citeStructure/@use = '@xml:id'"/>
  <!-- Name of file, provided by caller -->
  <xsl:param name="filename"/>
  <!--  clean url -->
  <xsl:variable name="_ext"/>
  
  <!-- Root authors, maybe replicated at chapter level -->
  <xsl:variable name="author-fields">
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt">
      <xsl:for-each select="tei:author|tei:principal">
        <xsl:variable name="value">
          <xsl:apply-templates select="." mode="key"/>
        </xsl:variable>
        <xsl:if test="position() = 1">
          <alix:field name="author1" type="category" value="{normalize-space($value)}"/>
        </xsl:if>
        <alix:field name="author" type="facet" value="{normalize-space($value)}"/>
      </xsl:for-each>
    </xsl:for-each>
  </xsl:variable>

  <xsl:variable name="rights">
    <xsl:choose>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt[not(tei:availability)]"/>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability[not(@status)]"/>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability[@status='free']"/>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability/tei:licence[contains(@target, 'creativecommons.org')]"/>
      <xsl:otherwise>
        <xsl:for-each
          select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability/*">
          <xsl:apply-templates select="."/>
        </xsl:for-each>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:variable>

  <xsl:variable name="hourglass">
    <xsl:if test="/*/@cert and /*/@cert = 'low'"> hourglass</xsl:if>
  </xsl:variable>

  <!-- Get metas as a global var to insert fields in all chapters -->
  <xsl:variable name="info">
    <xsl:if test="$rights != ''">
      <alix:field name="rights" type="store">
        <xsl:copy-of select="$rights"/>
      </alix:field>
    </xsl:if>
  </xsl:variable>


  <!-- tags to add at text level (not the book cover) for better stats -->
  <xsl:variable name="tags">
    <xsl:for-each select="/*/tei:teiHeader/tei:profileDesc/tei:textClass/tei:keywords//tei:term">
      <xsl:variable name="value">
        <xsl:apply-templates select="." mode="key"/>
      </xsl:variable>
      <xsl:choose>
        <xsl:when test="normalize-space($value) = ''"/>
        <xsl:when test="@type and normalize-space(@type) != ''">
          <alix:field name="{@type}" type="facet" value="{normalize-space($value)}"/>
        </xsl:when>
        <xsl:otherwise>
          <alix:field name="term" type="facet" value="{normalize-space($value)}"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:variable>
  
  <xsl:variable name="byline">
    <xsl:choose>
      <xsl:when test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct">
        <xsl:apply-templates select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct" mode="byline"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt" mode="byline"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:variable>

  <!-- an html bibliographic line -->
  <xsl:variable name="bibl-book">
    <xsl:choose>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'html:title']">
        <xsl:apply-templates
          select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'html:title']/node()"
        />
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'zotero']">
        <xsl:apply-templates
          select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'zotero']/node()"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:if test="$byline != ''">
          <span class="byline">
            <xsl:copy-of select="$byline"/>
          </span>
        </xsl:if>
        <xsl:if test="$doctitle != ''">
          <xsl:text> </xsl:text>
          <em class="title">
            <xsl:copy-of select="$doctitle"/>
          </em>
        </xsl:if>
        <xsl:variable name="year" select="substring($docdate, 1, 4)"/>
        <xsl:if test="string(number($year)) != 'NaN'">
          <xsl:text> </xsl:text>
          <span class="year">
            <xsl:text>(</xsl:text>
            <xsl:value-of select="$year"/>
            <xsl:text>)</xsl:text>
          </span>
        </xsl:if>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:variable>

  <xsl:template match="/alix:*" priority="1">
    <xsl:copy-of select="."/>
  </xsl:template>

  <!-- Root -->
  <xsl:template match="/*">
    <xsl:choose>
      <xsl:when test="@type='article'">
        <alix:document xmlns:epub="http://www.idpf.org/2007/ops"
          xmlns="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype">article</xsl:with-param>
          </xsl:call-template>
        </alix:document>
      </xsl:when>
      <xsl:when test="@type='book'">
        <alix:book xmlns:epub="http://www.idpf.org/2007/ops" xmlns="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype">book</xsl:with-param>
          </xsl:call-template>
        </alix:book>
      </xsl:when>
      <xsl:when test="@type='document'">
        <alix:document xmlns="http://www.w3.org/1999/xhtml"
          xmlns:epub="http://www.idpf.org/2007/ops">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype">document</xsl:with-param>
          </xsl:call-template>
        </alix:document>
      </xsl:when>
      <!-- let it like that for obvie -->
      <xsl:when test="true()">
        <alix:book xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype">book</xsl:with-param>
          </xsl:call-template>
        </alix:book>
      </xsl:when>
      <!--There are chapters -->
      <xsl:when test=".//tei:div[key('split', generate-id())]">
        <alix:book xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype">book</xsl:with-param>
          </xsl:call-template>
        </alix:book>
      </xsl:when>
      <xsl:otherwise>
        <alix:document xmlns="http://www.w3.org/1999/xhtml"
          xmlns:epub="http://www.idpf.org/2007/ops">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype">document</xsl:with-param>
          </xsl:call-template>
        </alix:document>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template name="alix:root">
    <xsl:param name="doctype"/>
    <xsl:variable name="url">
      <xsl:if
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct/tei:analytic/tei:*[@target]">
        <xsl:value-of
          select="(/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct/tei:analytic/tei:*[@target])[1]/@target"
        />
      </xsl:if>
    </xsl:variable>
    <xsl:attribute name="xml:id">
      <xsl:choose>
        <xsl:when test="/*/@xml:id and /*/@xml:id != ''">
          <xsl:value-of select="@xml:id"/>
        </xsl:when>
        <xsl:when test="$filename != ''">
          <xsl:value-of select="$filename"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:message terminate="no">NO id for this document, will be hard to retrieve. Set
            xsl:param $filename on call, or set /tei:TEI/@xml:id in your sourcefile</xsl:message>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:attribute>
    <xsl:if test="/*/@cert">
      <alix:field name="cert" type="category" value="{normalize-space(/*/@cert)}"/>
    </xsl:if>
    <alix:field name="title" type="store" value="{normalize-space($doctitle)}"/>
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:notesStmt">
      <xsl:call-template name="note-bibl"/>
    </xsl:for-each>
    
    <xsl:copy-of select="$author-fields"/>
    <xsl:copy-of select="$info"/>
    <!-- Date of global book -->
    <xsl:variable name="year" select="substring($docdate, 1, 4)"/>
    <xsl:if test="string(number($year)) != 'NaN'">
      <alix:field name="year" type="int">
        <xsl:attribute name="value">
          <xsl:value-of select="$year"/>
        </xsl:attribute>
      </alix:field>
    </xsl:if>
    <xsl:if test="@type">
      <alix:field name="type" type="category" value="{@type}"/>
    </xsl:if>
    <alix:field name="toc" type="text">
      <xsl:call-template name="toc">
        <xsl:with-param name="class"/>
      </xsl:call-template>
    </alix:field>
    <xsl:if test="normalize-space($byline) != ''">
      <alix:field name="byline" type="store">
        <xsl:copy-of select="$byline"/>
      </alix:field>
    </xsl:if>
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[1]">
      <alix:field name="source" type="store">
        <xsl:apply-templates/>
      </alix:field>
    </xsl:for-each>
    <xsl:call-template name="links"/>
    <xsl:choose>
      <xsl:when test="$doctype = 'book'">
        <!-- No tags for a book -->
        <!-- process chapters -->
        <xsl:apply-templates mode="alix" select="*"/>
      </xsl:when>
      <xsl:otherwise>
        <!-- Do not copy tags for book field cover -->
        <xsl:copy-of select="$tags"/>
        <alix:field name="content" type="text">
          <xsl:variable name="head" select="/tei:TEI/tei:text/tei:body/tei:head"/>
          <xsl:variable name="first-non-header" select="
            (/tei:TEI/tei:text/tei:body/tei:*[not(self::tei:argument)]
            [not(self::tei:byline)]
            [not(self::tei:cb)]
            [not(self::tei:dateline)]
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
            <div class="{$doctype}-flow{$hourglass}" data-slug="{@xml:id}">
              <xsl:if test="normalize-space($byline) != ''">
                <xsl:attribute name="data-byline">
                  <xsl:value-of select="normalize-space($byline)"/>
                </xsl:attribute>
              </xsl:if>
              <xsl:if test="normalize-space($year) != ''">
                <xsl:attribute name="data-year">
                  <xsl:value-of select="normalize-space($year)"/>
                </xsl:attribute>
              </xsl:if>
              <header class="{$doctype}-header">
                <xsl:apply-templates select="$first-non-header/preceding-sibling::node()">
                  <xsl:with-param name="level" select="1"/>
                </xsl:apply-templates>
              </header>
              <div>
                <xsl:attribute name="class">
                  <xsl:text>col2</xsl:text>
                  <xsl:if test="$rights != ''"> rights</xsl:if>
                </xsl:attribute>
                <div class="body">
                  <xsl:apply-templates
                    select="$first-non-header | $first-non-header/following-sibling::node()">
                    <xsl:with-param name="level" select="1"/>
                  </xsl:apply-templates>
                </div>
                <xsl:call-template name="footnotes">
                  <xsl:with-param name="tei" select="/tei:TEI/tei:text"/>
                </xsl:call-template>
              </div>
            </div>
        </alix:field>
        <alix:field name="word2vec" type="text" source="content"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Default mode alix -->
  <xsl:template match="tei:teiHeader" mode="alix"/>
  <xsl:template match="/tei:TEI/tei:text/tei:front" mode="alix"/>
  <xsl:template match="/tei:TEI/tei:text/tei:back" mode="alix"/>
  <xsl:template match="*" mode="alix">
    <xsl:apply-templates select="*" mode="alix"/>
  </xsl:template>

  <!-- Do not output pages -->
  <xsl:template match="tei:pb" priority="2">
    <xsl:text>&#10;</xsl:text>
  </xsl:template>
  <!-- no output -->
  <xsl:template match="tei:trailer" priority="1"/>

  <xsl:template mode="alix" match="
    tei:text | tei:group | tei:body |
    tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6 | tei:div7
    ">
    <xsl:choose>
      <!-- part with sections to split (as piaget-site.xsl): a chapter for its own content
      before its first section, if substantial, then the sections -->
      <xsl:when test="descendant::*[key('split', generate-id())]">
        <xsl:variable name="before" select="generate-id((
            tei:back | tei:body | tei:front | tei:group
          | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6
          )[1])"/>
        <xsl:variable name="blocks" select="tei:*[following-sibling::*[generate-id(.) = $before]]"/>
        <xsl:if test="$blocks[not(self::tei:head)][not(self::tei:pb)][not(self::tei:index)][not(self::tei:note[@type = 'bibl'])]">
          <xsl:call-template name="chapter"/>
        </xsl:if>
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      <!-- declared section -->
      <xsl:when test="
           contains(@type, 'article')
        or contains(@type, 'chapter')
        or contains(@subtype, 'split')
        or contains(@type, 'act')
        or contains(@type, 'poem')
        or contains(@type, 'letter')
        ">
        <xsl:call-template name="chapter"/>
      </xsl:when>
      <!-- section container -->
      <xsl:when test="
      descendant::*[
        contains(@type, 'article')
        or contains(@type, 'chapter')
        or contains(@subtype, 'split')
        or contains(@type, 'act')
        or contains(@type, 'poem')
        or contains(@type, 'letter')
       ]">
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      <!-- blocks of text, open a chapter -->
      <xsl:when test="tei:argument | tei:l | tei:list | tei:p | tei:s | tei:table">
        <xsl:call-template name="chapter"/>
      </xsl:when>
      <xsl:when test="self::tei:body">
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      <!-- Don’t be intelligent
      <xsl:when test="./*//tei:head[contains(., 'Chapitre') or contains(., 'chapitre')]">
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      -->
      <!-- maybe not best grain -->
      <xsl:otherwise>
        <xsl:call-template name="chapter"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template name="next">
    <xsl:choose>
      <xsl:when test="following-sibling::*[1]">
        <xsl:apply-templates select="following-sibling::*[1]" mode="analytic"/>
      </xsl:when>
      <xsl:when test="following::*[1]">
        <xsl:variable name="next"
          select="following::*[1]/descendant::*[contains(' article chapter act poem letter ', @type) or @subtype = 'split'][1]"/>
        <xsl:choose>
          <xsl:when test="$next">
            <xsl:apply-templates select="$next" mode="analytic"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:apply-templates select="following::*[1]" mode="analytic"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <xsl:template name="prev">
    <xsl:choose>
      <xsl:when test="preceding-sibling::*[1]">
        <xsl:apply-templates select="preceding-sibling::*[1]" mode="analytic"/>
      </xsl:when>
      <xsl:when test="preceding::*[1][not(ancestor-or-self::tei:teiHeader)]">
        <xsl:apply-templates select="preceding::*[1]" mode="analytic"/>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="*" mode="analytic">
    <xsl:for-each
      select="ancestor-or-self::*[not(self::tei:TEI)][not(self::tei:text)][not(self::tei:body)]">
      <xsl:if test="position() != 1"> — </xsl:if>
      <xsl:apply-templates select="." mode="title"/>
    </xsl:for-each>
  </xsl:template>


  <xsl:template name="bibl-booktitle">
    <xsl:apply-templates select="tei:monogr/tei:title/node()"/>
    <xsl:for-each select="(tei:monogr/tei:edition)[1]">
      <xsl:text> ; </xsl:text>
      <xsl:choose>
        <!-- NaN -->
        <xsl:when test="not(number(.) = number(.))">
          <xsl:value-of select="."/>
        </xsl:when>
        <!-- no precision for first edition -->
        <xsl:when test="number(.) = 1"/>
        <xsl:otherwise>
          <xsl:value-of select="."/>
          <xsl:text>ᵉ ed.</xsl:text>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>

  <xsl:template name="chapter">
    <xsl:variable name="url">
      <xsl:if test="tei:note[@type = 'bibl']/tei:biblStruct/tei:analytic/tei:*[@target]">
        <xsl:value-of
          select="(tei:note[@type = 'bibl']/tei:biblStruct/tei:analytic/tei:*[@target])[1]/@target"
        />
      </xsl:if>
    </xsl:variable>
    <xsl:variable name="booktitle">
      <xsl:choose>
        <xsl:when test="tei:note[@type = 'bibl']/tei:biblStruct">
          <xsl:for-each select="(tei:note[@type = 'bibl']/tei:biblStruct)[1]">
            <xsl:call-template name="bibl-booktitle"/>
          </xsl:for-each>
        </xsl:when>
        <xsl:when test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct">
          <xsl:for-each
            select="(/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct)[1]">
            <xsl:call-template name="bibl-booktitle"/>
          </xsl:for-each>
        </xsl:when>
        <xsl:otherwise>
          <xsl:apply-templates
            select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt/tei:title/node()"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <alix:chapter>
      <!-- id is here supposed to be unique ; maybe dangerous… -->
      <xsl:if test="@xml:id">
        <xsl:attribute name="xml:id">
          <xsl:value-of select="@xml:id"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:variable name="byline">
        <xsl:choose>
          <xsl:when test="tei:note[@type = 'bibl']/tei:biblStruct">
            <xsl:apply-templates select="tei:note[@type = 'bibl']/tei:biblStruct" mode="byline"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:copy-of select="$byline"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <xsl:if test="normalize-space($byline) != ''">
        <alix:field name="byline" type="store">
          <xsl:value-of select="normalize-space($byline)"/>
        </alix:field>
      </xsl:if>
      <xsl:if test="/*/@type and normalize-space(/*/@xml:id) != ''">
        <alix:field name="bookid" type="category" value="{normalize-space(/*/@xml:id)}"/>
      </xsl:if>
      <xsl:choose>
        <xsl:when test="@cert and normalize-space(@cert) != ''">
          <alix:field name="cert" type="category" value="{normalize-space(@cert)}"/>
        </xsl:when>
        <xsl:when test="/*/@cert and normalize-space(/*/@cert) != ''">
          <alix:field name="cert" type="category" value="{normalize-space(/*/@cert)}"/>
        </xsl:when>
      </xsl:choose>
      <xsl:choose>
        <xsl:when test="@type and normalize-space(@type) != ''">
          <alix:field name="type" type="category" value="{normalize-space(@type)}"/>
        </xsl:when>
        <xsl:when test="/*/@type and normalize-space(/*/@type) != ''">
          <alix:field name="type" type="category" value="{normalize-space(/*/@type)}"/>
        </xsl:when>
      </xsl:choose>
      <!-- local date or replicate book date ? -->
      <xsl:variable name="chapyear" select="substring(@when, 1, 4)"/>
      <xsl:variable name="bookyear" select="substring($docdate, 1, 4)"/>
      <xsl:variable name="year">
        <xsl:choose>
          <xsl:when test="string(number($chapyear)) != 'NaN'">
            <xsl:value-of select="$chapyear"/>
          </xsl:when>
          <xsl:when test="string(number($bookyear)) != 'NaN'">
            <xsl:value-of select="$bookyear"/>
          </xsl:when>
        </xsl:choose>
      </xsl:variable>
      <xsl:if test="$year != ''">
        <alix:field name="year" type="int" value="{$year}"/>
      </xsl:if>
      <xsl:copy-of select="$author-fields"/>
      <!-- If source -->
      <xsl:for-each select="(tei:head/tei:note/tei:bibl[@type = 'source'])[1]">
        <alix:field name="source" type="store">
          <xsl:apply-templates/>
        </alix:field>
      </xsl:for-each>
      
      <xsl:call-template name="note-bibl"/>
      <!-- replication of tags from parent -->
      <xsl:copy-of select="$tags"/>
      <xsl:copy-of select="$info"/>
      <!-- by chapter metadata -->

      <alix:field name="toclocal" type="store">
        <xsl:call-template name="toclocal"/>
      </alix:field>
      <alix:field name="content" type="text">

          <xsl:variable name="first-non-header" select="
            (tei:*[not(self::tei:argument)]
            [not(self::tei:byline)]
            [not(self::tei:cb)]
            [not(self::tei:dateline)]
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
        <div class="chapter-flow{$hourglass}" data-slug="{@xml:id}">
          <xsl:if test="normalize-space($byline) != ''">
            <xsl:attribute name="data-byline">
              <xsl:value-of select="normalize-space($byline)"/>
            </xsl:attribute>
          </xsl:if>
          <xsl:if test="normalize-space($year) != ''">
            <xsl:attribute name="data-year">
              <xsl:value-of select="normalize-space($year)"/>
            </xsl:attribute>
          </xsl:if>
          <header class="chapter-header">
            <xsl:apply-templates select="$first-non-header/preceding-sibling::node()">
              <xsl:with-param name="level" select="1"/>
            </xsl:apply-templates>
          </header>
          <div>
            <xsl:attribute name="class">
              <xsl:text>col2</xsl:text>
              <xsl:if test="$rights != ''"> rights</xsl:if>
            </xsl:attribute>
            <xsl:choose>
              <!-- it’s a part -->
              <xsl:when test="descendant::*[key('split', generate-id())]">
                <!-- take content before sections -->
                <xsl:variable name="first-div" select="(
                    tei:back
                  | tei:body
                  | tei:front
                  | tei:group
                  | tei:div
                  | tei:div0
                  | tei:div1
                  | tei:div2
                  | tei:div3
                  | tei:div4
                  | tei:div5
                  | tei:div6
                  )[1]"/>
                  <xsl:variable name="before" select="$first-div/preceding-sibling::node()"/>
                  <div class="body">
                    <xsl:value-of select="$lf"/>
                    <xsl:apply-templates
                      select="$first-non-header | $first-non-header/following-sibling::node()[count(. | $before) = count($before)]">
                      <xsl:with-param name="level" select="1"/>
                    </xsl:apply-templates>
                  </div>
                  <xsl:call-template name="footnotes">
                    <xsl:with-param name="tei" select="$first-div/preceding-sibling::node()"/>
                  </xsl:call-template>
              </xsl:when>
              <xsl:otherwise>
                <div class="body">
                  <xsl:value-of select="$lf"/>
                  <xsl:apply-templates
                    select="$first-non-header | $first-non-header/following-sibling::node()">
                    <xsl:with-param name="level" select="1"/>
                  </xsl:apply-templates>
                </div>
                <xsl:call-template name="footnotes"/>
              </xsl:otherwise>
            </xsl:choose>
          </div>
          </div>
      </alix:field>
      <alix:field name="word2vec" type="text" source="content"/>
      <!--
      <alix:field name="analytic" type="meta">
        <xsl:call-template name="analytic"/>
      </alix:field>
      <xsl:variable name="pages">
        <xsl:call-template name="pages"/>
      </xsl:variable>
      <xsl:if test="$pages != ''">
        <alix:field name="pages" type="meta">
          <xsl:copy-of select="$pages"/>
        </alix:field>
      </xsl:if>
      <xsl:variable name="prev">
        <xsl:call-template name="prev"/>
      </xsl:variable>
      <xsl:if test="$prev != ''">
        <alix:field name="prev" type="store">
          <xsl:value-of select="$prev"/>
        </alix:field>
      </xsl:if>
      <xsl:variable name="next">
        <xsl:call-template name="next"/>
      </xsl:variable>
      <xsl:if test="$next != ''">
        <alix:field name="next" type="store">
          <xsl:value-of select="$next"/>
        </alix:field>
      </xsl:if>
      -->
      <!-- get the internal links -->
      <xsl:call-template name="links"/>
    </alix:chapter>
  </xsl:template>
  <!-- links supposed internal -->
  <xsl:template name="links">
    <xsl:variable name="links">
      <xsl:for-each select=".//tei:ref">
        <xsl:sort select="@target"/>
        <xsl:variable name="target" select="normalize-space(@target)"/>
        <xsl:choose>
          <xsl:when test="$target = ''"/>
          <xsl:when test="starts-with($target, 'http')"/>
          <xsl:otherwise>
            <alix:field name="link" type="facet" value="{$target}"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </xsl:variable>
    <xsl:for-each select="exslt:node-set($links)/*">
      <xsl:variable name="value" select="@value"/>
      <xsl:choose>
        <xsl:when test="preceding-sibling::*[@value = $value]"/>
        <xsl:otherwise>
          <xsl:copy-of select="."/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>
  <!-- Terms in subtitle could be boosted ? -->
  <xsl:template name="children">
    <xsl:for-each select=".//tei:div">
      <alix:field name="child" type="text">
        <xsl:apply-templates select="." mode="title"/>
      </alix:field>
    </xsl:for-each>
  </xsl:template>
  <xsl:template name="parents">
    <xsl:for-each select="ancestor-or-self::*">
      <!-- <xsl:sort order="descending" select="position()"/> -->
      <xsl:choose>
        <xsl:when test="self::tei:TEI"/>
        <xsl:when test="self::tei:text"/>
        <xsl:when test="self::tei:body"/>
        <xsl:otherwise>
          <alix:field name="parent" type="text">
            <xsl:apply-templates select="." mode="title"/>
          </alix:field>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>

  <xsl:template name="note-bibl">
    <xsl:for-each select="tei:note[@type = 'bibl'][1]">
      <xsl:for-each select="processing-instruction('title')">
        <alix:field name="html:title" type="store">
          <xsl:value-of select="."/>
        </alix:field>
      </xsl:for-each>
      <xsl:for-each select="processing-instruction('JSON-LD')">
        <alix:field name="json-ld" type="store">
          <xsl:value-of select="."/>
        </alix:field>
      </xsl:for-each>
      <xsl:for-each select="tei:bibl[@type = 'hit'][1]">
        <alix:field name="docline" type="store">
          <xsl:apply-templates/>
        </alix:field>
      </xsl:for-each>
    </xsl:for-each>
  </xsl:template>

  <xsl:template match="tei:div/tei:note[@type = 'bibl']" priority="2">
    <!-- metadata, no output -->
  </xsl:template>
</xsl:transform>
